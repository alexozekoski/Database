package github.alexozk.database.migration;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.Database;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelUtil;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * Inserts rows described as JSON through the models (so casts, listeners and defaults apply).
 *
 * <p>A single model takes a {@code JsonArray} of objects; several models take {@code {"table_name": [...]}}. Every
 * call runs in one transaction: when a row cannot be inserted, no row is kept and the method returns
 * {@code false}. An {@code id} given in a row is kept (and the PostgreSQL sequence moved past it), so that rows of
 * other models can point at it. A value that cannot be converted to its field type (text in a number field, for
 * example) is stored as {@code NULL} and reported on the terminal with {@link LogDatabase#warn(String)}.</p>
 *
 * @author alexo
 */
public abstract class SeederUtil {

    /**
     * Not meant to be created: every method is static.
     */
    public SeederUtil() {
    }

    /** Class whose class loader resolves seed resources in {@link #getResourceAsStream(String)}. */
    public static Class DEFAULT_SEEDER_CLASS_PACKAGE = null;

    /** Prefix added to resource names in {@link #getResourceAsStream(String)}. */
    public static String DEFAULT_SEEDER_PATH = "";

    /**
     * Opens a seed resource relative to {@link #DEFAULT_SEEDER_PATH}.
     *
     * @param file the resource name
     * @return the stream, or {@code null} when not found
     */
    public static InputStream getResourceAsStream(String file) {
        return DEFAULT_SEEDER_CLASS_PACKAGE.getResourceAsStream(DEFAULT_SEEDER_PATH + file);
    }

    /**
     * Inserts one row per object of a JSON array read from a stream.
     *
     * @param database the database
     * @param modelClass the model class
     * @param input the JSON array (up to 10 MB)
     * @return {@code false} on error
     */
    public static boolean json(Database database, Class<? extends Model<?>> modelClass, InputStream input) {
        try {
            byte[] data = new byte[1024 * 1024 * 10];
            int rs = 0;
            int t;
            do {
                t = input.read(data, rs, data.length - rs);
                if (t != -1) {
                    rs += t;
                }
            } while (rs < data.length && t > 0);
            return json(database, modelClass, JsonParser.parseString(new String(data, 0, rs)).getAsJsonArray(), false);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }

    }

    /**
     * Inserts one row per object of a JSON array.
     *
     * @param database the database
     * @param modelClass the model class
     * @param array the rows
     * @return {@code false} on error
     */
    public static boolean json(Database database, Class<? extends Model<?>> modelClass, JsonArray array) {
        return json(database, modelClass, array, false);
    }

    /**
     * Inserts one row per object of a JSON array.
     *
     * @param database the database
     * @param modelClass the model class
     * @param array the rows
     * @param debugger enables the debugger flag of each model
     * @return {@code false} on error
     */
    public static boolean json(Database database, Class<? extends Model<?>> modelClass, JsonArray array, boolean debugger) {
        try {
            database.executeTransaction(transaction -> {
                String table = ModelUtil.getTable(modelClass);
                if (insertRows(database, modelClass, table == null ? modelClass.getSimpleName() : table, array, debugger)) {
                    syncSequences(database, modelClass, table);
                }
            });
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }
        return true;
    }

    /**
     * Inserts the rows of one model. An {@code id} (any serial primary key) given in a row is kept, so that rows of
     * other models can point at it; a value that cannot be converted to its field type is stored as {@code NULL}
     * and reported with {@link LogDatabase#warn(String)}.
     *
     * @return whether a row was inserted with an explicit serial key
     * @param database the database
     * @param classe the model class
     * @param table the table name, for messages
     * @param array the rows
     * @param debugger whether the SQL is printed
     * @throws Exception when a row cannot be read or inserted
     */
    private static boolean insertRows(Database database, Class<? extends Model> classe, String table, JsonArray array,
            boolean debugger) throws Exception {
        Field[] serials = ModelUtil.getPrimaryColumns(classe);
        boolean explicitKey = false;
        for (int i = 0; i < array.size(); i++) {
            JsonObject row = array.get(i).getAsJsonObject();
            Model model = Model.tryNewInstance(classe, database);
            model.setDatabase(database);
            model.setDebugger(debugger);
            if (model.set(row, true, false, false, true) == null) {
                throw new IllegalArgumentException("Row " + i + " of " + table + " cannot be read: " + row);
            }
            boolean keepKey = false;
            for (Field field : serials) {
                Column column = field.getAnnotation(Column.class);
                JsonElement value = row.get(jsonName(column));
                if (column.serial() && value != null && !value.isJsonNull()) {
                    ModelUtil.set(model, new ArrayList<>(), field, value);
                    keepKey = true;
                }
            }
            warnUnconverted(model, table, i, row);
            ModelUtil.insert(model, keepKey);
            explicitKey |= keepKey;
        }
        return explicitKey;
    }

    /**
     * The JSON key of a column: its {@code name}, or its {@code value} when no name is set.
     *
     * @param column the annotation
     * @return the key
     */
    private static String jsonName(Column column) {
        return !column.name().isEmpty() ? column.name() : column.value();
    }

    /**
     * Reports the values of the row that were given but could not be converted (the field stayed null).
     *
     * @param model the model filled from the row
     * @param table the table name
     * @param index the row number
     * @param row the JSON row
     */
    private static void warnUnconverted(Model model, String table, int index, JsonObject row) {
        for (Field field : ModelUtil.getAllColumns(model.getClass(), true, false, false, true, false)) {
            Column column = field.getAnnotation(Column.class);
            JsonElement value = row.get(jsonName(column));
            if (value != null && !value.isJsonNull() && ModelUtil.getObject(model, field) == null) {
                LogDatabase.warn("seed of " + table + ", row " + index + ", column \"" + column.value() + "\": the value "
                        + value + " is not a valid " + field.getType().getSimpleName() + ", so NULL is stored instead");
            }
        }
    }

    /**
     * Moves the sequences of serial keys past the ids inserted explicitly (PostgreSQL).
     *
     * @param database the database
     * @param classe the model class
     * @param table the table name
     * @throws Exception when a sequence cannot be changed
     */
    private static void syncSequences(Database database, Class<? extends Model> classe, String table) throws Exception {
        for (Field field : ModelUtil.getPrimaryColumns(classe)) {
            Column column = field.getAnnotation(Column.class);
            if (column.serial()) {
                database.syncSequence(table, column.value());
            }
        }
    }

    /**
     * Inserts rows of several models from a JSON object read from a stream.
     *
     * @param database the database
     * @param models the model classes, matched by table name
     * @param input the JSON object (up to 10 MB)
     * @param debugger enables the debugger flag of each model
     * @return {@code false} on error
     */
    public static boolean json(Database database, List<Class<? extends Model>> models, InputStream input, boolean debugger) {
        try {

            byte[] data = new byte[1024 * 1024 * 10];
            int rs = 0;
            int t;
            do {
                t = input.read(data, rs, data.length - rs);
                if (t != -1) {
                    rs += t;
                }
            } while (rs < data.length && t > 0);
            return json(database, models, new String(data, 0, rs), debugger);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }

    }

    /**
     * Inserts rows of several models from a JSON file.
     *
     * @param database the database
     * @param models the model classes, matched by table name
     * @param file the JSON file
     * @param debugger enables the debugger flag of each model
     * @return {@code false} on error
     */
    public static boolean json(Database database, List<Class<? extends Model>> models, File file, boolean debugger) {
        try {
            InputStream in = new FileInputStream(file);
            byte[] data = new byte[(int) file.length()];
            in.read(data);
            in.close();
            return json(database, models, new String(data), debugger);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }

    }

    /**
     * Inserts rows of several models from a JSON file.
     *
     * @param database the database
     * @param models the model classes, matched by table name
     * @param file the JSON file
     * @return {@code false} on error
     */
    public static boolean json(Database database, List<Class<? extends Model>> models, File file) {
        return json(database, models, file, false);
    }

    /**
     * Inserts rows of several models from a JSON object read from a stream.
     *
     * @param database the database
     * @param models the model classes, matched by table name
     * @param input the JSON object
     * @return {@code false} on error
     */
    public static boolean json(Database database, List<Class<? extends Model>> models, InputStream input) {
        return json(database, models, input, false);
    }

    /**
     * Inserts rows of several models; unknown table names are ignored.
     *
     * @param database the database
     * @param models the model classes, matched by table name
     * @param data {@code {"table_name": [rows]}}
     * @return {@code false} on error
     */
    public static boolean json(Database database, List<Class<? extends Model>> models, JsonObject data) {
        return json(database, models, data, false);
    }

    /**
     * Inserts rows of several models; unknown table names are ignored.
     *
     * <p>The rows are inserted model by model in foreign-key order ({@link Migration#sortByDependencies(List)}),
     * whatever the order of the keys in the JSON, and all in one transaction: when a row cannot be inserted nothing is
     * kept.</p>
     *
     * @param database the database
     * @param models the model classes, matched by table name, in any order
     * @param json {@code {"table_name": [rows]}}
     * @param debugger enables the debugger flag of each model
     * @return {@code false} on error (and then no row was inserted)
     */
    public static boolean json(Database database, List<Class<? extends Model>> models, JsonObject json, boolean debugger) {
        try {
            List<Class<? extends Model>> ordered = Migration.sortByDependencies(models);
            database.executeTransaction(transaction -> {
                for (Class<? extends Model> classe : ordered) {
                    String table = ModelUtil.getTable(classe);
                    if (table == null || !json.has(table)) {
                        continue;
                    }
                    if (insertRows(database, classe, table, json.get(table).getAsJsonArray(), debugger)) {
                        syncSequences(database, classe, table);
                    }
                }
            });
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }
        return true;
    }

    /**
     * Inserts rows of several models from JSON text.
     *
     * @param database the database
     * @param models the model classes, matched by table name
     * @param data the JSON object as text
     * @param debugger enables the debugger flag of each model
     * @return {@code false} on error
     */
    public static boolean json(Database database, List<Class<? extends Model>> models, String data, boolean debugger) {
        return json(database, models, JsonParser.parseString(data).getAsJsonObject(), debugger);
    }

}
