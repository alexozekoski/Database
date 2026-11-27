package github.alexozk.database.model;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.lang.reflect.Field;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import github.alexozk.database.Database;
import github.alexozk.database.DatabaseException;
import github.alexozk.database.DatabaseTransaction;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.query.Query;
import github.alexozk.database.query.QueryModel;
import github.alexozk.database.validation.Validator;
import java.lang.reflect.Constructor;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Base class of annotated models: maps the public fields annotated with {@link Column} to a table declared with
 * {@link Table}, and provides CRUD, JSON conversion, validation and lifecycle hooks.
 *
 * <pre>{@code
 * @Table("users")
 * public class User extends Model<User> {
 *     @Column(value = "id", primary = true, serial = true)
 *     public Long id;
 *
 *     @Column(value = "name", notnull = true)
 *     public String name;
 * }
 *
 * User user = new User().setDatabase(db);
 * user.name = "Ana";
 * user.tryInsert();
 * }</pre>
 *
 * <p>Fields must be {@code public}. Lifecycle methods ({@link #onInsert()}, {@link #afterUpdate(String[])}...) can be
 * overridden per class; global {@link ModelListener}s registered with {@link #addListener(Class, ModelListener)}
 * run after them, on a copy of the list and outside any lock, so a listener may use any database and may add or
 * remove listeners (the change applies from the next event). Extend {@link ModelSerial} to get {@code id}, {@code created} and {@code updated} columns.</p>
 *
 * @param <T> the concrete model type (used by the fluent methods)
 *
 * @author Usuario
 */
public class Model<T extends Model<T>> {

    /** Database assigned to new instances that are created without one; {@code null} by default. */
    public static Database DEFAULT_DATABASE = null;

    /** Database used by the instance methods ({@code insert}, {@code update}, queries). */
    private Database database = DEFAULT_DATABASE;

    /** Length of {@code String} columns that declare neither {@code varchar} nor {@code text}. */
    public static int DEFAULT_VARCHAR_SIZE = 255;

    /** Whether the SQL this model runs is printed. */
    private boolean debugger;

    /**
     * Global listeners by model class. Prefer {@link #addListener(Class, ModelListener)} and
     * {@link #removeListener(Class, ModelListener)}.
     */
    public static final Map<Class<? extends Model>, List<ModelListener>> LISTENERS = Collections.synchronizedMap(new HashMap());

    /** Creates a model bound to {@link #DEFAULT_DATABASE}. */
    public Model() {

    }

    /**
     * Creates a model bound to a database.
     *
     * @param database the database used by CRUD operations
     */
    public Model(Database database) {
        this.database = database;
    }

    /**
     * Creates a model, fills it from JSON and inserts it (see {@link #create(JsonObject)}).
     *
     * @param values the column values
     */
    public Model(JsonObject values) {
        create(values);
    }

    /**
     * Starts a query for a model class on {@link #DEFAULT_DATABASE}.
     *
     * @param <M> the model type
     * @param classe the model class
     * @return a new query
     */
    public static <M extends Model<M>> QueryModel<M> query(Class<M> classe) {
        return Model.query(classe, DEFAULT_DATABASE);
    }

    /**
     * Starts a query for a model class.
     *
     * @param <M> the model type
     * @param classe the model class
     * @param database the database
     * @return a new query
     */
    public static <M extends Model<M>> QueryModel<M> query(Class<M> classe, Database database) {
        return database.query(classe);
    }

    /**
     * Creates an instance with the no-argument constructor, without throwing.
     *
     * @param <M> the model type
     * @param classe the model class
     * @return the instance, or {@code null} on error
     */
    public static <M extends Model> M newInstance(Class<M> classe) {
        return newInstance(classe, null);
    }

    /**
     * Creates an instance bound to a database, without throwing; prefers a {@code (Database)} constructor.
     *
     * @param <M> the model type
     * @param classe the model class
     * @param database the database, or {@code null}
     * @return the instance, or {@code null} on error
     */
    public static <M extends Model> M newInstance(Class<M> classe, Database database) {
        try {
            return tryNewInstance(classe, database);
        } catch (Exception e) {
            LogDatabase.printError(e);
        }
        return null;
    }

    /**
     * Creates an instance with the no-argument constructor.
     *
     * @param <M> the model type
     * @param classe the model class
     * @return the instance
     * @throws Exception if the class cannot be instantiated
     */
    public static <M extends Model> M tryNewInstance(Class<M> classe) throws Exception {
        return tryNewInstance(classe, null);
    }

    /**
     * Creates an instance bound to a database; prefers a {@code (Database)} constructor.
     *
     * @param <M> the model type
     * @param classe the model class
     * @param database the database, or {@code null}
     * @return the instance
     * @throws Exception if no suitable constructor exists or it fails
     */
    public static <M extends Model> M tryNewInstance(Class<M> classe, Database database) throws Exception {
        Constructor constructor;
        if (database != null) {
            try {
                constructor = classe.getConstructor(Database.class);
                if (constructor != null) {
                    return (M) constructor.newInstance(database);
                }
            } catch (Exception ex) {

            }
        }
        constructor = classe.getConstructor();
        if (constructor != null) {
            M model = (M) constructor.newInstance();
            if (database != null) {
                model.setDatabase(database);
            }
            return model;
        }
        throw new Exception("A constructor without arguments or with database was not found");
    }

    /**
     * Registers a global listener for every instance of a model class.
     *
     * @param <M> the model type
     * @param model the model class
     * @param action the listener
     */
    public static <M extends Model> void addListener(Class<M> model, ModelListener<M> action) {
        synchronized (LISTENERS) {
            List<ModelListener> actions = LISTENERS.get(model);
            if (actions == null) {
                actions = Collections.synchronizedList(new ArrayList());
                LISTENERS.put(model, actions);
            }
            actions.add(action);
        }
    }

    /**
     * Removes a global listener.
     *
     * @param <M> the model type
     * @param model the model class
     * @param action the listener
     * @return {@code true} if it was registered
     */
    public static <M extends Model> boolean removeListener(Class<M> model, ModelListener<M> action) {
        synchronized (LISTENERS) {
            List<ModelListener> actions = LISTENERS.get(model);
            if (actions != null) {
                return actions.remove(action);
            }
            return false;
        }
    }

    /**
     * Returns the global listeners of a model class.
     *
     * @param <M> the model type
     * @param model the model class
     * @return the listeners, or {@code null} when none was ever registered
     */
    public static <M extends Model> List<ModelListener> getListeners(Class<M> model) {
        synchronized (LISTENERS) {
            return LISTENERS.get(model);
        }
    }

    /**
     * Registers a global listener for the class of this model.
     *
     * @param action the listener
     */
    public void addListener(ModelListener action) {
        addListener(this.getClass(), action);
    }

    /**
     * Returns the global listeners of the class of this model.
     *
     * @return the listeners, or {@code null}
     */
    public List<ModelListener> getListeners() {
        return getListeners(this.getClass());
    }

    /**
     * Returns the table name declared with {@link Table}.
     *
     * @return the table name
     */
    public String table() {
        return ModelUtil.getTable(this.getClass());
    }

    /**
     * Returns every annotated column as a quoted {@code "table"."column"} reference.
     *
     * @return the quoted columns
     */
    public String[] columns() {
        int total = 0;

        for (Field field : this.getClass().getFields()) {
            if (field.getAnnotation(Column.class
            ) != null) {
                total++;
            }
        }
        String[] valores = new String[total];
        total = 0;
        String table = table();

        for (Field field : this.getClass().getFields()) {
            if (field.getAnnotation(Column.class
            ) != null) {
                valores[total++] = Query.parseColumn(table, ((Column) field.getAnnotation(Column.class
                )).value(), getDatabase().getDialect());
            }
        }
        return valores;
    }

    /**
     * Returns the fields marked {@code primary = true}.
     *
     * @return the primary key fields
     */
    public Field[] getPrimaryColumns() {
        return ModelUtil.getPrimaryColumns(getClass());
    }

    /**
     * Returns the annotated fields that are not primary keys.
     *
     * @return the fields
     * @throws IllegalArgumentException never in practice
     * @throws IllegalAccessException never in practice
     */
    public Field[] getNormalColumns() throws IllegalArgumentException, IllegalAccessException {
        return ModelUtil.getNormalColumns(getClass());
    }

    /**
     * Fills the listed properties from JSON (all fillable properties when none is listed).
     *
     * @param json the values by JSON property name
     * @param fields the properties to copy
     * @return this model, or {@code null} on error
     */
    public T set(JsonObject json, String... fields) {
        if (fields == null || fields.length == 0) {
            return set(json);
        } else {
            JsonObject values = new JsonObject();
            for (String f : fields) {
                if (json.has(f)) {
                    values.add(f, json.get(f));
                }
            }
            return set(values);
        }
    }

    /**
     * Fills the fillable columns ({@code fill = true}) from JSON; keys are the {@code name} (or {@code value}) of each column.
     *
     * @param json the values
     * @return this model, or {@code null} on error
     */
    public T set(JsonObject json) {
        return set(json, false, false, false, true);
    }

    /**
     * Fills columns from JSON.
     *
     * @param json the values
     * @param forceFill {@code true} to also fill columns declared with {@code fill = false}
     * @return this model, or {@code null} on error
     */
    public T set(JsonObject json, boolean forceFill) {
        return set(json, false, false, false, !forceFill);
    }

    /**
     * Truncates {@code String} fields to their column length ({@code varchar}, or {@link #DEFAULT_VARCHAR_SIZE}).
     *
     * @param columns the columns to truncate, or none for all
     */
    public void cutOffStringLength(String... columns) {
        ModelUtil.cutOffStringLength(this, columns);
    }

    /**
     * Counts rows of this model's table where {@code column = value}.
     *
     * @param column the column
     * @param value the value
     * @return the number of rows, or {@code -1} on error
     */
    public long countIfExist(String column, Object value) {
        return query().where(column, value).count();
    }

    /**
     * Returns whether a row exists with {@code column = value}.
     *
     * @param column the column
     * @param value the value
     * @return {@code true} if at least one row matches
     */
    public boolean checkIfExist(String column, Object value) {
        return countIfExist(column, value) > 0;
    }

    /**
     * Fills the insertable columns from JSON and inserts the row.
     *
     * @param json the values
     * @return this model, or {@code null} when filling or inserting failed
     */
    public T create(JsonObject json) {
        if (set(json, true, false, false, true) != null && insert()) {
            return (T) this;
        } else {
            return null;
        }
    }

    /**
     * Hook called before {@link #set(JsonObject, boolean, boolean, boolean, boolean)} copies the values; may change the JSON.
     *
     * @param json the incoming values
     */
    public void onFill(JsonObject json) {

    }

    /**
     * Creates a new instance with the same column values and database.
     *
     * @return the copy
     */
    public T clone() {
        T model = (T) newInstance(getClass(), getDatabase());
        model.copy((T) this);
        return model;
    }

    /**
     * Copies every column value from another model.
     *
     * @param model the source
     */
    public void copy(T model) {
        try {
            Field[] fields = ModelUtil.getAllColumns(getClass());
            for (Field field : fields) {
                if (!field.getDeclaringClass().isInstance(model)) {
                    continue;
                }
                field.set(this, field.get(model));
            }
        } catch (Exception e) {
            LogDatabase.printError(e);
        }
    }

    /**
     * Fills columns from JSON, restricted to the columns allowed for the given operations.
     *
     * @param json the values by JSON property name
     * @param insert only columns with {@code insert = true}
     * @param update only columns with {@code update = true}
     * @param select only columns with {@code select = true}
     * @param fill only columns with {@code fill = true}
     * @return this model, or {@code null} on error
     */
    public T set(JsonObject json, boolean insert, boolean update, boolean select, boolean fill) {
        onFill(json);
        try {
            Field[] campos = ModelUtil.getAllColumns(getClass(), insert, update, select, fill, false);
            List<Model> stack = new ArrayList();

            for (Field campo : campos) {
                Column col = campo.getAnnotation(Column.class);
                String prop = !col.name().isEmpty() ? col.name() : col.value();
                if (json.has(prop)) {
                    JsonElement valor = json.get(prop);
                    ModelUtil.set(this, stack, campo, valor);
                }
            }
        } catch (Exception e) {
            LogDatabase.printError(e);
            return null;
        }

        return (T) this;
    }

    /**
     * Returns the compact JSON text of {@link #toJson()}.
     *
     * @return the JSON text
     */
    public String toJsonString() {
        return toJsonString(false);
    }

    /**
     * Returns the JSON text of {@link #toJson()}.
     *
     * @param formated {@code true} to pretty-print
     * @return the JSON text
     */
    public String toJsonString(boolean formated) {
        if (formated) {
            return ModelUtil.toJsonFormatted(toJson());
        } else {
            return toJson().toString();
        }
    }

    /**
     * Converts the model to JSON; the argument is reserved for subclasses.
     *
     * @param args ignored by the default implementation
     * @return the JSON object
     */
    public JsonObject toJson(JsonObject args) {
        return toJson();
    }

    /**
     * Converts the listed columns (all when none) to JSON; columns with {@code json = false} are skipped.
     *
     * @param columns the columns to export
     * @return the JSON object
     */
    public JsonObject toJson(String... columns) {
        return toJson(false, columns);
    }

    /**
     * Converts every exportable column ({@code json = true}) to JSON.
     *
     * @return the JSON object
     */
    public JsonObject toJson() {
        return toJson(false);
    }

    /**
     * Converts columns to JSON.
     *
     * @param force {@code true} to include columns declared with {@code json = false}
     * @param columns the columns to export, or none for all
     * @return the JSON object
     */
    public JsonObject toJson(boolean force, String... columns) {
        return ModelUtil.toJson(this, force, columns);
    }

    /**
     * Hook to adjust the JSON produced by {@link #toJson(boolean, String...)}.
     *
     * @param data the generated JSON
     * @param force whether hidden columns were included
     * @param columns the requested columns
     * @return the JSON to return
     */
    public JsonObject onToJson(JsonObject data, boolean force, String... columns) {
        return data;
    }

    /**
     * Updates the row, or inserts it when no row was updated.
     *
     * @return {@code true} when a row was updated or inserted
     */
    public boolean save() {
        return update() || insert();
    }

    /**
     * Updates the row, or inserts it when no row was updated.
     *
     * @return {@code true}
     * @throws Exception if the database operation fails
     */
    public boolean trySave() throws Exception {
        if (!tryUpdate()) {
            tryInsert();
        }
        return true;
    }

    /**
     * Inserts the row without throwing.
     *
     * @param columns the columns to write, or none for every insertable column
     * @return {@code false} on error
     */
    public boolean insert(String... columns) {
        try {
            ModelUtil.insert(this, columns);
            return true;
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }
    }

    /**
     * Inserts the row with every insertable column; a generated key is copied back into the model.
     *
     * <p>Runs {@code onInsert}/{@code afterInsert} hooks and listeners.</p>
     *
     * @throws Exception if the database operation fails
     */
    public void tryInsert() throws Exception {
        tryInsert(new String[0]);
    }

    /**
     * Inserts the row; a generated key is copied back into the model.
     *
     * @param columns the columns to write, or none for every insertable column
     * @throws Exception if the database operation fails
     */
    public void tryInsert(String... columns) throws Exception {
        ModelUtil.insert(this, columns);
    }

    /**
     * Inserts the row with every insertable column, without throwing.
     *
     * @return {@code false} on error
     */
    public boolean insert() {
        return insert(new String[0]);
    }

    /**
     * Updates the row identified by the primary key columns.
     *
     * <p>Runs {@code onUpdate}/{@code afterUpdate} hooks and listeners.</p>
     *
     * @param columns the columns to write, or none for every updatable column
     * @return {@code true} if a row was updated
     * @throws Exception if the database operation fails
     */
    public boolean tryUpdate(String... columns) throws Exception {
        return ModelUtil.update(this, columns);
    }

    /**
     * Updates every updatable column, without throwing.
     *
     * @return {@code true} if a row was updated
     */
    public boolean update() {
        return update(new String[0]);
    }

    /**
     * Updates the given columns, without throwing.
     *
     * @param columns the columns to write, or none for every updatable column
     * @return {@code true} if a row was updated
     */
    public boolean update(String... columns) {
        try {
            return tryUpdate(columns);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return false;
    }

    /**
     * Copies the current row of a result set into the model (only the columns present in the row).
     *
     * @param res the result set positioned on a row
     * @throws SQLException if a column cannot be read
     * @throws IllegalArgumentException if a value does not fit a field
     * @throws IllegalAccessException if a field is not accessible
     */
    public void fill(ResultSet res) throws SQLException, IllegalArgumentException, IllegalAccessException {
        ReferenceLoader loader = ReferenceLoader.enter();
        boolean success = false;
        try {
            ModelUtil.fill(this, res, new ArrayList());
            loader.register(this);
            success = true;
        } finally {
            ModelUtil.exitLoader(loader, success);
        }
    }

    /**
     * Deletes the row identified by the primary key columns.
     *
     * <p>Runs {@code onDelete} and, when a row was deleted, {@code afterDelete}.</p>
     *
     * @return {@code true} if a row was deleted
     * @throws SQLException if the statement fails
     * @throws Exception if the database operation fails
     */
    public boolean tryDelete() throws SQLException, Exception {
        return ModelUtil.delete(this);
    }

    /**
     * Deletes the row, without throwing.
     *
     * @return {@code true} if a row was deleted
     */
    public boolean delete() {
        try {
            return tryDelete();
        } catch (Exception e) {
            LogDatabase.printError(e);
        }
        return false;
    }

    /**
     * Starts a query for this model's class on its database.
     *
     * @return a new query
     */
    public QueryModel<T> query() {
        return database.query((Class<T>) getClass());
    }

    /**
     * Copy of the global listeners of this model's class. The list's lock is held only while copying and is released
     * before any listener runs, so a listener that uses a {@link github.alexozk.database.SynchronizedDatabase} cannot
     * deadlock with another thread that holds that database (in a transaction) and fires an event of this class, and
     * a listener may add or remove listeners while it runs.
     *
     * @return the listeners, possibly empty
     */
    private List<ModelListener> listenersSnapshot() {
        List<ModelListener> actions = getListeners();
        if (actions == null) {
            return Collections.emptyList();
        }
        synchronized (actions) {
            return new ArrayList<>(actions);
        }
    }

    /** Runs {@link #onInsert()} and the {@code onInsert} listeners. */
    protected void executeOnInsert() {
        onInsert();
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.onInsert(this);
            });
        }
    }

    /** Runs {@link #afterInsert()} and the {@code afterInsert} listeners. */
    protected void executeAfterInsert() {
        afterInsert();
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.afterInsert(this);
            });
        }
    }

    /** Runs {@link #onSelect()} and the {@code onSelect} listeners. */
    protected void executeOnSelect() {
        onSelect();
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.onSelect(this);
            });
        }
    }

    /** Runs {@link #afterSelect()} and the {@code afterSelect} listeners. */
    protected void executeAfterSelect() {
        afterSelect();
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.afterSelect(this);
            });
        }
    }

    /**
     * Runs {@link #onUpdate(String[])} and the {@code onUpdate} listeners.
     *
     * @param columns the columns being updated
     */
    protected void executeOnUpdate(String[] columns) {
        onUpdate(columns);
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.onUpdate(this, columns);
            });
        }
    }

    /**
     * Runs {@link #afterUpdate(String[])} and the {@code afterUpdate} listeners.
     *
     * @param columns the columns that were updated
     */
    protected void executeAfterUpdate(String[] columns) {
        afterUpdate(columns);
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.afterUpdate(this, columns);
            });
        }
    }

    /** Runs {@link #onDelete()} and the {@code onDelete} listeners. */
    protected void executeOnDelete() {
        onDelete();
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.onDelete(this);
            });
        }
    }

    /** Runs {@link #afterDelete()} and the {@code afterDelete} listeners. */
    protected void executeAfterDelete() {
        afterDelete();
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.afterDelete(this);
            });
        }
    }

    /**
     * Runs {@link #onRefresh(String[])} and the {@code onRefresh} listeners.
     *
     * @param columns the columns being reloaded
     */
    protected void executeOnRefesh(String[] columns) {
        onRefresh(columns);
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.onRefresh(this, columns);
            });
        }
    }

    /**
     * Runs {@link #afterRefresh(String[])} and the {@code afterRefresh} listeners.
     *
     * @param columns the columns that were reloaded
     */
    protected void executeAfterRefresh(String[] columns) {
        afterRefresh(columns);
        List<ModelListener> actions = listenersSnapshot();
        if (actions != null) {
            actions.forEach((action) -> {
                action.afterRefresh(this, columns);
            });
        }
    }

    /** Hook called before a row is copied into this model. */
    public void onSelect() {

    }

    /** Hook called after a row was copied into this model. */
    public void afterSelect() {

    }

    /** Hook called before the INSERT; changes made here are saved. */
    public void onInsert() {

    }

    /** Hook called after the INSERT, with generated keys already filled. */
    public void afterInsert() {

    }

    /**
     * Hook called before the UPDATE; changes made here are saved.
     *
     * @param columns the columns being updated (empty for all)
     */
    public void onUpdate(String[] columns) {

    }

    /**
     * Hook called after the UPDATE.
     *
     * @param columns the columns that were updated
     */
    public void afterUpdate(String[] columns) {

    }

    /** Hook called before the DELETE. */
    public void onDelete() {

    }

    /** Hook called after a row was deleted. */
    public void afterDelete() {

    }

    /**
     * Hook called before the model is reloaded.
     *
     * @param columns the columns being reloaded ({@code null} or empty for all)
     */
    public void onRefresh(String[] columns) {

    }

    /**
     * Hook called after the model was reloaded.
     *
     * @param columns the columns that were reloaded
     */
    public void afterRefresh(String[] columns) {

    }

    /**
     * Runs a transaction on this model's database without throwing.
     *
     * @param databaseTransaction the work to run
     * @param errorCallback receives the error, or {@code null} to only log it
     * @see Database#executeTransaction(DatabaseTransaction, DatabaseException)
     */
    public void executeTransaction(DatabaseTransaction databaseTransaction, DatabaseException errorCallback) {
        getDatabase().executeTransaction(databaseTransaction, errorCallback);
    }

    /**
     * Runs a transaction on this model's database.
     *
     * @param databaseTransaction the work to run
     * @throws Exception the exception thrown by the block, after the rollback
     * @see Database#executeTransaction(DatabaseTransaction)
     */
    public void executeTransaction(DatabaseTransaction databaseTransaction) throws Exception {
        getDatabase().executeTransaction(databaseTransaction);
    }

    /**
     * Returns the database used by this model.
     *
     * @return the database, or {@code null}
     */
    public Database getDatabase() {
        return database;
    }

    /**
     * Sets the database used by this model.
     *
     * @param database the database
     * @return this model
     */
    public T setDatabase(Database database) {
        this.database = database;
        return (T) this;
    }

    /**
     * Counts every row of this model's table.
     *
     * @return the number of rows, or {@code -1} on error
     */
    public long count() {
        return query().count();
    }

    /**
     * Counts the distinct non-null values of a column.
     *
     * @param colmun the column
     * @return the number of distinct values, or {@code -1} on error
     */
    public long countDistinct(String colmun) {
        return query().countDistinct(colmun);
    }

    /**
     * Returns the debugger flag of this model.
     *
     * @return the flag
     */
    public boolean isDebugger() {
        return debugger;
    }

    /**
     * Sets the debugger flag of this model.
     *
     * @param debugger the flag
     * @return this model
     */
    public T setDebugger(boolean debugger) {
        this.debugger = debugger;
        return (T) this;
    }

    /**
     * Returns the pending migration of this model's table.
     *
     * @return the migration
     * @throws SQLException if the metadata cannot be read
     * @see Database#migrate(Class)
     */
    public github.alexozk.database.migration.Table migrate() throws SQLException {
        return getDatabase().migrate(this.getClass());
    }

    /**
     * Returns the pretty-printed JSON of the model.
     *
     * @return the JSON text
     */
    @Override
    public String toString() {
        return toJsonString(true);
    }

    /**
     * Returns the annotated fields allowed for the given operations.
     *
     * @param insert only insertable columns
     * @param update only updatable columns
     * @param select only selectable columns
     * @param fill only fillable columns
     * @param validate only validated columns
     * @return the fields
     */
    public Field[] getAllColumns(boolean insert, boolean update, boolean select, boolean fill, boolean validate) {
        return ModelUtil.getAllColumns(this.getClass(), insert, update, select, fill, validate);
    }

    /**
     * Hook for custom validation, called for every validated column after the annotation rules.
     *
     * <pre>{@code
     * public void onValidateColumn(Column column, Object value, Validator validator) {
     *     if ("email".equals(column.value()) && value != null && !value.toString().contains("@")) {
     *         validator.addInvalid(Invalid.CODE_INVALID_VALUE, "Invalid e-mail");
     *     }
     * }
     * }</pre>
     *
     * @param column the column annotation
     * @param value the current field value
     * @param validator collects the errors of the column
     */
    public void onValidateColumn(Column column, Object value, Validator validator) {

    }

    /**
     * Validates every column.
     *
     * @return {@code null} when valid, otherwise {@code {"column": [{"code", "message", "meta"}]}}
     */
    public JsonObject validate() {
        return validate(new String[0]);
    }

    /**
     * Validates the given columns (all when none); nested models are validated too.
     *
     * @param columns the columns, by JSON name; use {@code "field.sub"} for nested models
     * @return {@code null} when valid, otherwise the errors by column
     */
    public JsonObject validate(String... columns) {
        return ModelUtil.validate(this, columns);
    }

    /**
     * Returns the pretty-printed result of {@link #validate()}.
     *
     * @return the JSON text ({@code null} when valid)
     */
    public String validateToString() {
        return ModelUtil.toJsonFormatted(validate());
    }

    /**
     * Reloads every column from the database using the primary key.
     *
     * @throws Exception if the database operation fails
     */
    public void tryRefresh() throws Exception {
        tryRefresh((String[]) null);
    }

    /**
     * Reloads the given columns (all when none), without throwing.
     *
     * @param columns the columns to reload
     * @return {@code false} on error
     */
    public boolean refresh(String... columns) {
        try {
            ModelUtil.refresh(this, columns);
            return true;
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }
    }

    /**
     * Reloads the given columns (all when none) from the database using the primary key.
     *
     * @param columns the columns to reload
     * @throws Exception if the database operation fails
     */
    public void tryRefresh(String... columns) throws Exception {
        ModelUtil.refresh(this, columns);
    }

    /**
     * Returns the identity hash. Models are compared by identity ({@link Object#equals(Object)}), so the hash must not
     * change when a column changes: otherwise a model put in a {@code HashSet} or used as a {@code HashMap} key could
     * no longer be found or removed after being edited.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }

}
