package github.alexozk.database.query;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import github.alexozk.database.model.Model;
import github.alexozk.database.Database;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelUtil;
import java.lang.reflect.Field;
import java.util.List;
import github.alexozk.database.LogDatabase;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Query that maps rows into instances of a model class.
 *
 * <p>The model's selectable columns are selected by default and joins declared with {@code join = true} are added
 * automatically. Besides the fluent methods of {@link Query}, a query can be built from JSON with
 * {@link #query(JsonObject)}.</p>
 *
 * <pre>{@code
 * ModelList<User> adults = db.query(User.class)
 *         .where("age", ">=", 18)
 *         .orderByAsc("name")
 *         .tryGet();
 * User first = db.query(User.class).where("email", "ana@example.com").tryFirst();
 * }</pre>
 *
 * @param <M> the model type
 *
 * @author alexo
 */
public class QueryModel<M extends Model<M>> extends Query<QueryModel<M>> {

    /** The model class whose rows the query returns. */
    private Class<? extends Model<M>> classe;
    /** Tables {@link #query(JsonObject)} may join besides the foreign-key tables of the model. */
    private final List<String> jsonJoinTables = new ArrayList<>();
    /** Tables already joined by {@link #query(JsonObject)}, which later join conditions may reference. */
    private final List<String> jsonJoinedTables = new ArrayList<>();
    /**
     * Models allowed by {@link #allowJsonJoins(Class...)}, by table name: a JSON join to them may only use their
     * selectable columns.
     */
    private final java.util.Map<String, Class<?>> jsonJoinModels = new java.util.LinkedHashMap<>();

    /**
     * Creates a query for a model class.
     *
     * @param classe the model class (annotated with {@code @Table})
     * @param database the database
     */
    public QueryModel(Class<? extends Model<M>> classe, Database database) {
        super(database, ModelUtil.getTable(classe));
        CreatedClause[] joins = ModelUtil.getJoinColumn(classe, database);
        for (CreatedClause join : joins) {
            join(join);
        }
        setTable(ModelUtil.getTable(classe));
        setClasse(classe);
    }

    /**
     * Runs the query without throwing.
     *
     * @return the models, or {@code null} on error
     */
    public ModelList<M> get() {
        try {
            return tryGet(new ModelList(classe));
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return null;
    }

    /**
     * Runs the query into an existing list without throwing (models already in the list are reused).
     *
     * @param list the list to fill
     * @return the list, or {@code null} on error
     */
    public ModelList<M> get(ModelList<M> list) {
        try {
            return tryGet(list);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return null;
    }

    /**
     * Runs the query.
     *
     * @return one model per row
     * @throws IllegalAccessException if a field is not accessible
     * @throws IllegalArgumentException if a value does not fit a field
     * @throws SQLException if the query fails
     * @throws Exception on any other failure
     */
    public ModelList<M> tryGet() throws IllegalAccessException, IllegalArgumentException, SQLException, Exception {
        return tryGet(new ModelList(classe));
    }

    /**
     * Runs the query into an existing list: existing models are refreshed, missing ones created and extra ones removed.
     *
     * @param list the list to fill
     * @return the list
     * @throws IllegalAccessException if a field is not accessible
     * @throws IllegalArgumentException if a value does not fit a field
     * @throws SQLException if the query fails
     * @throws Exception on any other failure
     */
    public ModelList<M> tryGet(ModelList<M> list) throws IllegalAccessException, IllegalArgumentException, SQLException, Exception {
        // the references of the rows are loaded after the rows, together (see ReferenceLoader)
        github.alexozk.database.model.ReferenceLoader loader = github.alexozk.database.model.ReferenceLoader.enter();
        boolean success = false;
        try {
            readInto(list);
            success = true;
        } finally {
            loader.exit(success);
        }
        return list;
    }

    /**
     * Reads the rows of the query into a list, for {@link #tryGet(ModelList)}.
     *
     * @param list the list to fill
     * @throws Exception if the query fails
     */
    private void readInto(ModelList<M> list) throws Exception {
        tryExecuteSelect((resultset) -> {
            int pos = 0;
            while (resultset.next()) {
                boolean novo = pos >= list.size();
                M model = novo ? (M) Model.newInstance(classe) : list.get(pos);
                model.setDatabase(getDatabase());
                ModelUtil.select(model, resultset);
                if (novo) {
                    list.add(model);
                }
                pos++;
            }
            while (pos < list.size()) {
                list.remove(pos);
            }
        });
    }

    @Override
    public long tryCount() throws SQLException, Exception {
        long v = super.tryCount();
        return v;
    }

    /**
     * The selectable model field called {@code column} (column or field name), or {@code null}.
     *
     * @param column the column or field name
     * @param fields the model fields
     * @return the field, or {@code null} when no selectable field has that name
     */
    private Field canSelectColumn(String column, Field[] fields) {
        for (Field field : fields) {
            github.alexozk.database.model.Column c = field.getAnnotation(github.alexozk.database.model.Column.class);
            if (c.select() && (column.equals(c.value()) || (!c.name().isEmpty() && column.equals(c.name())))) {
                return field;
            }
        }
        return null;
    }

    @Override
    public long tryCountDistinct(String column) throws SQLException, Exception {
        Field[] fields = ModelUtil.getAllColumns(classe);
        if (canSelectColumn(column, fields) != null) {
            long v = super.tryCountDistinct(column);
            return v;
        }
        return -1;
    }

    /**
     * Adds {@code id = ?} and returns the first model, without throwing.
     *
     * @param id the id
     * @return the model, or {@code null} when not found or on error
     */
    public M get(Long id) {
        where("id", id);
        return first();
    }
    
     /**
      * Adds {@code id = ?} and returns the first model.
      *
      * @param id the id
      * @return the model, or {@code null} when not found
      * @throws IllegalArgumentException if a value does not fit a field
      * @throws SQLException if the query fails
      * @throws Exception on any other failure
      */
     public M tryGet(Long id) throws IllegalArgumentException, SQLException, Exception {
        where("id", id);
        return tryFirst();
    }

    /**
     * Returns the first model (adds LIMIT 1), without throwing.
     *
     * @return the model, or {@code null} when there are no rows or the query fails
     */
    public M first() {
        ModelList<M> list = limit(1).get();
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    /**
     * Returns the first model (adds LIMIT 1).
     *
     * @return the model, or {@code null} when there are no rows
     * @throws IllegalAccessException if a field is not accessible
     * @throws IllegalArgumentException if a value does not fit a field
     * @throws SQLException if the query fails
     * @throws Exception on any other failure
     */
    public M tryFirst() throws IllegalAccessException, IllegalArgumentException, SQLException, Exception {
        ModelList<M> list = limit(1).tryGet();
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * Applies a query described as JSON, as an HTTP API receives it. The format is documented in the README
     * ("Queries from JSON"); in short:
     *
     * <pre>
     * {
     *   "select":   ["id", "name"],                       // a column or an array of columns
     *   "where":    {"active": true,                      // column: value       (=, or IS NULL for null)
     *                "city": ["Recife", "Natal"],          // column: [values]    (IN)
     *                "age": {"&gt;=": 18, "&lt;": 65},           // column: {operator: value, ...}
     *                "or": [{"email": {"null": true}}, {"name": {"like": "A%"}}]},
     *   "orderBy":  ["-age", "name"],                     // "column", "-column" (descending) or {"column": "desc"}
     *   "groupBy":  ["city"],
     *   "limit": 20, "offset": 40,                        // or "page": 3, "pageSize": 20 (pages start at 1)
     *   "join":     {"table": "teams", "type": "left", "on": {"team_id": "id"}}
     * }
     * </pre>
     *
     * <p>Every entry of a {@code where} object must match ({@code AND}); {@code "and"} and {@code "or"} take an array
     * of conditions (or an object whose entries are the alternatives). Operators are those the dialect accepts
     * ({@code =}, {@code !=}, {@code >}, {@code like}, {@code in}, {@code between}...), case-insensitive;
     * {@code {"null": true}} and {@code {"null": false}} test for {@code NULL}.</p>
     *
     * <p>The JSON is client input. It can only name selectable columns of the model (by column or field name), and
     * join the tables the model references through a foreign key or that {@link #allowJsonJoins(String...)} lists;
     * values are always bound as parameters. Whatever cannot be applied (an unknown key or column, an operator the
     * dialect does not accept, a value of the wrong type, a join that is not allowed) is left out and reported with
     * {@link LogDatabase#warn(String)}, and the rest of the query applies.</p>
     *
     * @param json the query, or {@code null} for none
     * @return this query
     */
    public QueryModel<M> query(JsonObject json) {
        JsonQuery<M> parser = parser();
        parser.apply(json);
        remember(parser);
        return this;
    }

    /**
     * Creates the JSON parser for this query, aware of the tables JSON already joined.
     *
     * @return the parser
     */
    private JsonQuery<M> parser() {
        return new JsonQuery<>(this, classe, jsonJoinTables, jsonJoinedTables, jsonJoinModels);
    }

    /**
     * Keeps the tables a JSON query joined, so that later JSON joins of this query may reference them.
     *
     * @param parser the parser that ran
     */
    private void remember(JsonQuery<M> parser) {
        for (String table : parser.joined()) {
            if (!jsonJoinedTables.contains(table)) {
                jsonJoinedTables.add(table);
            }
        }
    }

    /**
     * Allows {@link #query(JsonObject)} to join these tables, besides the tables the model already references through
     * foreign keys. Call it before {@code query(json)}.
     *
     * @param tables the table names
     * @return this query
     */
    public QueryModel<M> allowJsonJoins(String... tables) {
        for (String table : tables) {
            if (table == null || table.trim().isEmpty()) {
                throw new IllegalArgumentException("Table name cannot be empty");
            }
            jsonJoinTables.add(table.trim());
        }
        return this;
    }

    /**
     * Allows {@link #query(JsonObject)} to join the tables of these models (their {@code @Table} names). The
     * {@code "on"} of such a join may only name selectable columns of the joined model, so a client cannot compare
     * with a column the model hides ({@code select = false}). Prefer this to {@link #allowJsonJoins(String...)}, which
     * cannot know which columns of a plain table are hidden.
     *
     * @param models the model classes
     * @return this query
     * @throws IllegalArgumentException for a class without {@code @Table}
     */
    public QueryModel<M> allowJsonJoins(Class<?>... models) {
        for (Class<?> model : models) {
            String table = ModelUtil.getTable(model);
            if (table == null) {
                throw new IllegalArgumentException(model + " has no @Table");
            }
            jsonJoinTables.add(table);
            jsonJoinModels.put(table.toLowerCase(java.util.Locale.ROOT), model);
        }
        return this;
    }

    /**
     * Adds WHERE conditions described as JSON, in the format of the {@code where} key of {@link #query(JsonObject)}
     * (an object, or an array of objects that must all match).
     *
     * @param json the conditions
     * @return this query
     */
    public QueryModel<M> where(JsonObject json) {
        parser().where(json);
        return this;
    }

    /**
     * Replaces the selected columns; names that are not selectable model columns are left out with a warning.
     *
     * @param columns the column names
     * @return this query
     */
    public QueryModel<M> select(JsonArray columns) {
        parser().select(columns);
        return this;
    }

    /**
     * Applies {@code limit}/{@code offset} or {@code page}/{@code pageSize} from JSON, capping the limit at
     * {@code max}: the query never returns more than {@code max} rows, also when the JSON asks for no limit.
     *
     * @param max the highest accepted limit ({@code 0} for no cap)
     * @param json an object with {@code limit} and {@code offset}, or {@code page} and {@code pageSize}; or {@code null}
     * @return this query
     */
    public QueryModel<M> limit(long max, JsonObject json) {
        if (json != null) {
            parser().paging(field(json, "limit"), field(json, "offset"), field(json, "page"), field(json, "pagesize"), max);
        }
        if (max > 0) {
            Long current = getLimitValue();
            if (current == null || current > max) {
                limit(max);
            }
        }
        return this;
    }

    /**
     * Reads a key ignoring case, {@code _} and {@code -} ({@code page_size} is {@code pagesize}).
     *
     * @param json the object
     * @param name the key, lower case without separators
     * @return the value, or {@code null} when absent
     */
    private static JsonElement field(JsonObject json, String name) {
        for (String key : json.keySet()) {
            if (key.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT).equals(name)) {
                return json.get(key);
            }
        }
        return null;
    }

    /**
     * Adds ORDER BY columns described as JSON, in the format of the {@code orderBy} key of {@link #query(JsonObject)}
     * ({@code {"column": "asc|desc"}}).
     *
     * @param json the order
     * @return this query
     */
    public QueryModel<M> orderBy(JsonObject json) {
        parser().orderBy(json);
        return this;
    }

    /**
     * Returns the model class.
     *
     * @return the class
     */
    public Class<? extends Model<M>> getClasse() {
        return classe;
    }

    /**
     * Sets the model class and selects its selectable columns.
     *
     * @param classe the class
     */
    public void setClasse(Class<? extends Model<M>> classe) {
        this.classe = classe;
        setDefaultColumns();
    }

    /** Adds every selectable column of the model to the SELECT. */
    public void setDefaultColumns() {
        Field[] fields = ModelUtil.getAllColumns(classe, false, false, true, false, false);
        for (Field field : fields) {
            github.alexozk.database.model.Column column = field.getAnnotation(github.alexozk.database.model.Column.class);
            select(column.value());
        }
    }

}
