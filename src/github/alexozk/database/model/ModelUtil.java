package github.alexozk.database.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import github.alexozk.database.Database;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.SQLite;
import github.alexozk.database.model.cast.Cast;
import github.alexozk.database.query.CreatedClause;
import github.alexozk.database.query.QueryType;
import github.alexozk.database.query.Query;
import github.alexozk.database.query.QueryModel;
import github.alexozk.database.validation.Validator;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.sql.Blob;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reflection helpers behind {@link Model}: column discovery, JSON and SQL conversion through {@link Cast}s and the
 * CRUD statements.
 *
 * @author alexo
 */
public class ModelUtil {

    /**
     * Not meant to be created: every method is static.
     */
    public ModelUtil() {
    }

    /** Converters by Java type; add an entry to support a new field type. */
    public static Map<Class, Cast> CASTS = defaultCasts();

    /** Models whose {@link #toJson(Model, boolean, String...)} is running in this thread, to cut reference cycles. */
    private static final ThreadLocal<java.util.Set<Model>> IN_JSON = ThreadLocal.withInitial(
            () -> Collections.newSetFromMap(new java.util.IdentityHashMap<>()));

    /**
     * The converters of the supported field types.
     *
     * @return a new map from Java type to converter
     */
    private static Map<Class, Cast> defaultCasts() {
        Map<Class, Cast> map = new HashMap();
        map.put(String.class, new github.alexozk.database.model.cast.CastString());

        addObjectPrimitive(long.class, Long.class, map, new github.alexozk.database.model.cast.CastLong());
        addObjectPrimitive(int.class, Integer.class, map, new github.alexozk.database.model.cast.CastInteger());
        addObjectPrimitive(double.class, Double.class, map, new github.alexozk.database.model.cast.CastDouble());
        addObjectPrimitive(byte.class, Byte.class, map, new github.alexozk.database.model.cast.CastByte());
        addObjectPrimitive(boolean.class, Boolean.class, map, new github.alexozk.database.model.cast.CastBoolean());
        addObjectPrimitive(char.class, Character.class, map, new github.alexozk.database.model.cast.CastCharacter());
        addObjectPrimitive(float.class, Float.class, map, new github.alexozk.database.model.cast.CastFloat());
        addObjectPrimitive(short.class, Short.class, map, new github.alexozk.database.model.cast.CastShort());

        map.put(JsonElement.class, new github.alexozk.database.model.cast.CastJson());
        map.put(JsonObject.class, new github.alexozk.database.model.cast.CastJson());
        map.put(JsonArray.class, new github.alexozk.database.model.cast.CastJson());

        map.put(java.sql.Date.class, new github.alexozk.database.model.cast.CastDate());
        map.put(java.sql.Timestamp.class, new github.alexozk.database.model.cast.CastTimestamp());
        map.put(java.sql.Time.class, new github.alexozk.database.model.cast.CastTime());
        map.put(java.util.Date.class, new github.alexozk.database.model.cast.CastDateUtil());
        //map.put(FileBase64.class, new github.alexozekoski.database.model.cast.CastFileBase64());
        map.put(Model.class, new github.alexozk.database.model.cast.CastModel());
        map.put(Enum.class, new github.alexozk.database.model.cast.CastEnum());
        map.put(Blob.class, new github.alexozk.database.model.cast.CastBlob());

        return map;
    }

    /**
     * Registers one converter for a primitive type and its wrapper.
     *
     * @param prim the primitive type, such as {@code int.class}
     * @param obj the wrapper type, such as {@code Integer.class}
     * @param map the converters
     * @param cast the converter
     */
    private static void addObjectPrimitive(Class prim, Class obj, Map<Class, Cast> map, Cast cast) {
        map.put(prim, cast);
        map.put(obj, cast);
    }

    /**
     * Returns the converter of a type (exact match first, then assignable types such as enums and models).
     *
     * @param type the field type
     * @return the converter, or {@code null} when the type is not supported
     */
    public static Cast getCast(Class type) {
        Cast cast = CASTS.get(type);
        if (cast != null) {
            return cast;
        }
        for (Class classe : CASTS.keySet()) {
            if (classe.isAssignableFrom(type)) {
                return CASTS.get(classe);
            }
        }
        return cast;
    }

    /**
     * Returns every annotated field.
     *
     * @param classe the model class
     * @return the fields
     */
    public static Field[] getAllColumns(Class classe) {
        return getAllColumns(classe, false, false, false, false, false);
    }

    /**
     * Returns the annotated fields with {@code validate = true}.
     *
     * @param classe the model class
     * @return the fields
     */
    public static Field[] getValidateColumns(Class classe) {
        return getAllColumns(classe, false, false, false, false, true);
    }

    /**
     * Finds the field of a column.
     *
     * @param classe the model class
     * @param column the column name ({@code value})
     * @return the field, or {@code null}
     */
    public static Field getColumn(Class classe, String column) {
        Field[] fields = getAllColumns(classe);
        for (Field field : fields) {
            Column col = field.getAnnotation(Column.class);
            if (col.value().equals(column)) {
                return field;
            }
        }
        return null;
    }

    /**
     * Truncates {@code String} fields to their column length.
     *
     * @param model the model
     * @param columns the columns to truncate, or none for all
     */
    public static void cutOffStringLength(Model model, String... columns) {
        List<String> list = new ArrayList();
        if (columns != null) {
            Collections.addAll(list, columns);
        }
        Field[] fields = getAllColumns(model.getClass());
        for (Field field : fields) {
            Column col = (Column) field.getAnnotation(Column.class);
            if (col != null && field.getType().equals(String.class) && (list.isEmpty() || list.contains(col.value()))) {
                String value = (String) getObject(model, field);
                if (value != null) {
                    int size = col.varchar() > 0 ? col.varchar() : (col.text() ? value.length() : Model.DEFAULT_VARCHAR_SIZE);
                    if (value.length() > size) {
                        try {
                            setField(model, field, value.substring(0, size));
                        } catch (Exception ex) {
                            LogDatabase.printError(ex);
                        }
                    }
                }
            }
        }
    }

    /**
     * Returns the fields marked {@code primary = true}.
     *
     * @param model the model class
     * @return the fields
     */
    public static Field[] getPrimaryColumns(Class model) {
        int total = 0;
        for (Field field : model.getFields()) {
            Column coluna = (Column) field.getAnnotation(Column.class);
            if (coluna != null && coluna.primary()) {
                total++;
            }
        }
        Field[] valores = new Field[total];
        total = 0;
        for (Field field : model.getFields()) {
            Column coluna = (Column) field.getAnnotation(Column.class);
            if (coluna != null && coluna.primary()) {
                valores[total++] = field;
            }
        }
        return valores;
    }

    /**
     * Returns the annotated fields that are not primary keys.
     *
     * @param model the model class
     * @return the fields
     * @throws IllegalArgumentException never in practice
     * @throws IllegalAccessException never in practice
     */
    public static Field[] getNormalColumns(Class model) throws IllegalArgumentException, IllegalAccessException {
        int total = 0;
        for (Field field : model.getFields()) {
            Column coluna = (Column) field.getAnnotation(Column.class);
            if (coluna != null && !coluna.primary()) {
                total++;
            }
        }
        Field[] valores = new Field[total];
        total = 0;
        for (Field field : model.getFields()) {
            Column coluna = (Column) field.getAnnotation(Column.class);
            if (coluna != null && !coluna.primary()) {
                valores[total++] = field;
            }
        }
        return valores;
    }

    /**
     * Returns the annotated fields that take part in migrations ({@code migration = true}).
     *
     * @param model the model class
     * @return the fields
     */
    public static Field[] getMigrationColumns(Class model) {
        Field[] mFields = model.getFields();
        List<Field> fields = new ArrayList<>(mFields.length);
        for (Field field : model.getFields()) {
            Column column = field.getAnnotation(Column.class);
            if (column != null && !column.value().isEmpty() && column.migration()) {
                fields.add(field);
            }
        }
        return fields.toArray(new Field[fields.size()]);

    }

    /**
     * Returns whether the column is read by SELECT.
     *
     * @param column the annotation
     * @return the flag
     */
    public static boolean canSelect(Column column) {
        return column.select() && !column.value().isEmpty();
    }

    /**
     * Returns whether the column is written by UPDATE.
     *
     * @param column the annotation
     * @return the flag
     */
    public static boolean canUpdate(Column column) {
        return column.update() && !column.value().isEmpty();
    }

    /**
     * Returns whether the column is written by INSERT.
     *
     * @param column the annotation
     * @return the flag
     */
    public static boolean canInsert(Column column) {
        return column.insert() && !column.value().isEmpty();
    }

    /**
     * Returns whether the column is filled by {@link Model#set(JsonObject)}.
     *
     * @param column the annotation
     * @return the flag
     */
    public static boolean canFill(Column column) {
        return column.fill();
    }

    /**
     * Describes the flags of a column annotation.
     *
     * @param column the annotation
     * @return {@code {"fill", "insert", "update", "text", "string", "notnull"}}, where {@code string} is the
     * {@code varchar} size ({@code -1} when not set)
     */
    public static JsonObject toJson(Column column) {
        JsonObject json = new JsonObject();
        json.addProperty("fill", column.fill());
        json.addProperty("insert", column.insert());
        json.addProperty("update", column.update());
        json.addProperty("text", column.text());
        json.addProperty("string", column.varchar());
        json.addProperty("notnull", column.notnull());
        return json;
    }

    /**
     * Returns whether the column references another table.
     *
     * @param column the annotation, or {@code null}
     * @return the flag
     */
    public static boolean isForeign(Column column) {
        return column != null && !column.value().isEmpty() && ((getTable(column.foreignKey()) != null) || !column.foreign().isEmpty() && !column.key().isEmpty());
    }

    /**
     * Returns the table referenced by a column.
     *
     * @param column the annotation
     * @return the table, or {@code null}
     */
    public static String getForeignTable(Column column) {
        String table = ModelUtil.getTable(column.foreignKey());
        if (table != null) {
            return table;
        } else {
            if (!column.foreign().isEmpty()) {
                return column.foreign();
            }
        }
        return null;
    }

    /**
     * Validates a model.
     *
     * @param model the model
     * @param columns the columns, or none for all
     * @return {@code null} when valid, otherwise the errors
     * @see Validator#validate(Model, String...)
     */
    public static JsonObject validate(Model model, String... columns) {
        return Validator.validate(model, columns);
    }

    /**
     * Builds the INNER JOINs of the columns declared with {@code join = true}.
     *
     * @param model the model class
     * @param database the database (for the dialect)
     * @return the raw join clauses
     */
    public static CreatedClause[] getJoinColumn(Class model, Database database) {
        Field[] mFields = model.getFields();
        List<CreatedClause> joins = new ArrayList<>(mFields.length);
        for (Field field : model.getFields()) {
            Column column = field.getAnnotation(Column.class);
            if (isForeign(column) && column.join()) {
                String table = getTable(column.foreignKey());
                String key = "id";
                if (table == null) {
                    table = column.foreign();
                    key = column.key();
                }
                String sql = database.getDialect().join("INNER JOIN", table,
                        table + "." + key, getTable(model) + "." + column.value(), QueryType.SELECT).getQuery();
                joins.add(CreatedClause.raw(sql));
            }
        }
        return joins.toArray(CreatedClause[]::new);
    }

    /**
     * Returns the annotated fields allowed for the given operations.
     *
     * @param model the model class
     * @param insert only insertable columns
     * @param update only updatable columns
     * @param select only selectable columns
     * @param fill only fillable columns
     * @param validate only validated columns
     * @return the fields
     */
    public static Field[] getAllColumns(Class model, boolean insert, boolean update, boolean select, boolean fill, boolean validate) {
        Field[] mFields = model.getFields();
        List<Field> fields = new ArrayList<>(mFields.length);
        for (Field field : model.getFields()) {
            Column column = field.getAnnotation(Column.class);
            if (column != null && isBlob(field, column)) {
                // refused everywhere the model is used, instead of being skipped by the paths that log errors
                throw new IllegalArgumentException(github.alexozk.database.model.cast.CastBlob.MESSAGE + " ("
                        + model.getName() + "." + field.getName() + ")");
            }
            if (column != null && (!insert || canInsert(column)) && (!update || canUpdate(column)) && (!select || canSelect(column)) && (!fill || canFill(column)) && (!validate || column.validate())) {
                fields.add(field);
            }
        }
        return fields.toArray(Field[]::new);
    }

    /**
     * Whether a column field holds {@link java.sql.Blob} values (alone, in an array or in a list).
     *
     * @param field the field
     * @param column its annotation
     * @return whether the field is a {@code java.sql.Blob} (or a list of them)
     */
    private static boolean isBlob(Field field, Column column) {
        Class<?> type = field.getType().isArray() ? field.getType().getComponentType() : field.getType();
        if (List.class.isAssignableFrom(type)) {
            type = column.listType();
        }
        return java.sql.Blob.class.isAssignableFrom(type);
    }

    /**
     * Converts a JSON value into the SQL value of a field.
     *
     * @param model the model, or {@code null}
     * @param stack models already resolved (avoids loops)
     * @param field the field
     * @param value the JSON value
     * @param where {@code true} when the value is used in a WHERE clause
     * @return the SQL value, or {@code null} on error
     */
    public static Object getQuery(Model model, List<Model> stack, Field field, JsonElement value, boolean where) {
        try {
            Class classe = field.getType();
            if (classe.isArray()) {
                classe = classe.getComponentType();
                Cast cast = getCast(classe);
                if (cast != null) {
                    return cast.fieldArrayToSql(model, field, classe, cast.jsonArrayToFieldArray(model, stack, field, classe, value), where);
                }
            } else if (List.class.isAssignableFrom(classe)) {
                // a list is stored like an array of its listType, so it is converted the same way
                classe = field.getAnnotation(Column.class).listType();
                Cast cast = getCast(classe);
                if (cast != null) {
                    return cast.fieldArrayToSql(model, field, classe, cast.jsonArrayToFieldArray(model, stack, field, classe, value), where);
                }
            } else {
                Cast cast = getCast(classe);
                if (cast != null) {
                    return cast.fieldToSql(model, field, classe, cast.jsonToField(model, stack, field, classe, value), where);
                }
            }
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return null;
    }

    /**
     * Converts a JSON value and assigns it to a field (primitives keep their value for {@code null}).
     *
     * @param model the model
     * @param stack models already resolved
     * @param field the field
     * @param value the JSON value
     * @throws IllegalArgumentException if the value does not fit the field
     * @throws IllegalAccessException if the field is not accessible
     */
    public static void set(Model model, List<Model> stack, Field field, JsonElement value) throws IllegalArgumentException, IllegalAccessException {
        Object ob = getField(model, stack, field, value);
        if (field.getType().isPrimitive() && ob == null) {
            return;
        }
        setField(model, field, ob);
    }

    /**
     * Assigns a value to a field, making it accessible temporarily.
     *
     * @param model the model
     * @param field the field
     * @param value the value
     * @throws IllegalArgumentException if the value does not fit the field
     * @throws IllegalAccessException if the field is not accessible
     */
    public static void setField(Model model, Field field, Object value) throws IllegalArgumentException, IllegalAccessException {
        boolean accessible = field.canAccess(model);
        try {
            field.setAccessible(true);
            field.set(model, value);
        } finally {
            field.setAccessible(accessible);
        }
    }

    /**
     * Reads a field.
     *
     * @param model the model
     * @param field the field
     * @return the value
     * @throws IllegalArgumentException if the field does not belong to the model
     * @throws IllegalAccessException if the field is not accessible
     */
    public static Object getFieldValue(Model model, Field field) throws IllegalArgumentException, IllegalAccessException {
        return field.get(model);
    }

    /**
     * Converts a JSON value into the Java value of a field (arrays and lists included).
     *
     * @param model the model
     * @param stack models already resolved
     * @param field the field
     * @param value the JSON value
     * @return the Java value, or {@code null} on error
     */
    public static Object getField(Model model, List<Model> stack, Field field, JsonElement value) {
        try {
            Class classe = field.getType();
            if (classe.isArray()) {
                classe = classe.getComponentType();
                Cast cast = getCast(classe);
                if (cast != null) {
                    return cast.jsonArrayToFieldArray(model, stack, field, classe, value);
                }
            } else if (List.class.isAssignableFrom(classe)) {
                classe = field.getAnnotation(Column.class).listType();
                List list = ModelList.class.isAssignableFrom(field.getType()) ? new ModelList(classe) : new ArrayList();
                Cast cast = getCast(classe);
                if (cast != null) {
                    Object array = cast.jsonArrayToFieldArray(model, stack, field, classe, value);
                    if (array != null) {
                        int size = Array.getLength(array);
                        for (int i = 0; i < size; i++) {
                            list.add(Array.get(array, i));
                        }
                        return list;
                    }
                }
            } else {
                Cast cast = getCast(classe);
                if (cast != null) {
                    return cast.jsonToField(model, stack, field, classe, value);
                }
            }
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return null;
    }

    /**
     * Converts the current value of a field into its SQL value.
     *
     * @param model the model
     * @param field the field
     * @param where {@code true} when the value is used in a WHERE clause
     * @return the SQL value, or {@code null} on error
     */
    public static Object getQuery(Model model, Field field, boolean where) {
        try {
            Class classe = field.getType();
            Object value = ModelUtil.getObject(model, field);
            if (classe.isArray()) {
                classe = classe.getComponentType();
                Cast cast = getCast(classe);
                if (cast != null) {
                    return cast.fieldArrayToSql(model, field, classe, value, where);
                }
            } else if (List.class.isAssignableFrom(classe)) {
                Cast cast = getCast(field.getAnnotation(Column.class).listType());
                if (cast != null) {
                    return cast.fieldArrayToSql(model, field, classe, value, where);
                }
            } else {
                Cast cast = getCast(classe);
                if (cast != null) {
                    return cast.fieldToSql(model, field, classe, value, where);
                }
            }
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return null;
    }

    /**
     * Converts a model to JSON.
     *
     * @param <T> the model type
     * @param model the model
     * @param force {@code true} to include columns declared with {@code json = false}
     * @param columns the columns to export, or none for all
     * @return the JSON object, after {@link Model#onToJson(JsonObject, boolean, String...)}
     */
    public static <T extends Model<T>> JsonObject toJson(Model<T> model, boolean force, String... columns) {
        java.util.Set<Model> active = IN_JSON.get();
        if (active.size() >= github.alexozk.database.model.cast.CastUtil.MAX_MODEL_DEPTH) {
            throw new DepthException("Models are nested more than " + github.alexozk.database.model.cast.CastUtil.MAX_MODEL_DEPTH
                    + " levels deep (" + model.getClass().getName() + ")");
        }
        boolean outermost = active.add(model);
        try {
            return toJsonFields(model, force, columns);
        } finally {
            if (outermost) {
                active.remove(model);
            }
        }
    }

    /**
     * Thrown by {@link #toJson(Model, boolean, String...)} for models nested deeper than
     * {@link github.alexozk.database.model.cast.CastUtil#MAX_MODEL_DEPTH} levels, instead of overflowing the stack.
     */
    public static final class DepthException extends IllegalArgumentException {

        /** Version of the serialized form. */
        private static final long serialVersionUID = 1L;

        /**
         * Creates the exception.
         *
         * @param message what is too deep
         */
        public DepthException(String message) {
            super(message);
        }
    }

    /**
     * Whether the model is being converted to JSON in this thread already, that is, it was reached again through its
     * own references (a node that is its own parent, two models that point to each other).
     *
     * @param model the model
     * @return {@code true} inside its own {@link #toJson(Model, boolean, String...)}
     */
    public static boolean isInJson(Model model) {
        return IN_JSON.get().contains(model);
    }

    /**
     * Converts the columns of a model to JSON, for {@link #toJson(Model, boolean, String...)}.
     *
     * @param <T> the model type
     * @param model the model
     * @param force {@code true} to include columns declared with {@code json = false}
     * @param columns the columns to export, or none for all
     * @return the JSON object, after {@link Model#onToJson(JsonObject, boolean, String...)}
     */
    private static <T extends Model<T>> JsonObject toJsonFields(Model<T> model, boolean force, String... columns) {
        JsonObject json = new JsonObject();
        Field[] campos = getAllColumns(model.getClass());
        List<String> select = columns == null ? new ArrayList<>() : Arrays.asList(columns);
        if (select.contains("*")) {
            select = new ArrayList<>();
        }
        for (Field campo : campos) {
            try {
                Column col = campo.getAnnotation(Column.class);
                String coluna = col.name().isEmpty() ? col.value() : col.name();
                if (force || (col.json() && (select.isEmpty() || select.contains(col.value())))) {
                    Object valor = campo.get(model);
                    Class type = campo.getType();
                    if (type.isArray()) {
                        type = type.getComponentType();
                        Cast cast = getCast(type);
                        if (cast != null) {
                            JsonElement value = cast.fieldArrayToJsonArray(model, campo, type, valor);
                            json.add(coluna, value == null ? JsonNull.INSTANCE : value);
                        }
                    } else if (List.class.isAssignableFrom(type)) {
                        type = campo.getAnnotation(Column.class).listType();
                        Cast cast = getCast(type);
                        if (cast != null) {
                            if (valor != null) {
                                List list = (List) valor;
                                valor = list.toArray();
                            }
                            JsonElement value = cast.fieldArrayToJsonArray(model, campo, type, valor);
                            json.add(coluna, value == null ? JsonNull.INSTANCE : value);
                        }
                    } else {
                        Cast cast = getCast(type);
                        if (cast != null) {
                            JsonElement value = cast.fieldToJson(model, campo, type, valor);
                            json.add(coluna, value == null ? JsonNull.INSTANCE : value);
                        }
                    }
                }
            } catch (DepthException tooDeep) {
                throw tooDeep;
            } catch (Exception e) {
                LogDatabase.printError(e);
            }
        }

        return model.onToJson(json, force, columns);
    }

    /**
     * Adds the SQL value of a field as an assignment of an INSERT or UPDATE.
     *
     * @param query the query being built
     * @param model the model
     * @param field the field
     * @param col the column annotation
     * @param value the field value
     * @throws Exception if the value cannot be converted
     */
    public static void set(QueryModel query, Model model, Field field, Column col, Object value) throws Exception {
        String coluna = col.value();
        Class classe = field.getType();

        if (classe.isArray()) {
            classe = classe.getComponentType();
            Cast cast = getCast(classe);
            if (cast != null) {
                query.set(coluna, cast.fieldArrayToSql(model, field, classe, value, false));
            }
        } else if (List.class.isAssignableFrom(classe)) {
            Cast cast = getCast(col.listType());
            if (cast != null) {
                if (value != null) {
                    List list = (List) value;
                    value = list.toArray((Object[]) Array.newInstance(col.listType(), list.size()));

                }
                query.set(coluna, cast.fieldArrayToSql(model, field, classe, value, false));
            }
        } else {
            Cast cast = getCast(classe);
            if (cast != null) {
                query.set(coluna, cast.fieldToSql(model, field, classe, value, false));
            }
        }
    }

    /**
     * Inserts a model inside a transaction and copies the generated key back. Null fields whose column declares a
     * {@code defaultValue} are left out so the database default applies.
     *
     * @param model the model
     * @param columns the columns to write, or none for every insertable column
     * @throws Exception if the database operation fails
     */
    public static void insert(Model model, String... columns) throws Exception {
        insert(model, false, columns);
    }

    /**
     * Inserts a model inside a transaction (see {@link #insert(Model, String...)}).
     *
     * @param model the model
     * @param keepSerial {@code true} to also write serial primary keys that have a value, instead of letting the
     * database generate them (used by seeds; on PostgreSQL call {@link Database#syncSequence} afterwards)
     * @param columns the columns to write, or none for every insertable column
     * @throws Exception if the database operation fails
     */
    public static void insert(Model model, boolean keepSerial, String... columns) throws Exception {
        model.executeOnInsert();
        model.executeTransaction((Database database) -> {

            QueryModel query = model.query();
            Field[] campos = getNormalColumns(model.getClass());
            List<String> list = new ArrayList<>();
            if (columns != null) {
                Collections.addAll(list, columns);
            }
            for (Field campo : campos) {
                Column column = campo.getAnnotation(Column.class);
                Object value = campo.get(model);
                if (value == null && !column.defaultValue().isEmpty() && !list.contains(column.value())) {
                    continue; // let the database apply the column DEFAULT
                }
                if ((column.insert() && list.isEmpty()) || list.contains(column.value())) {
                    set(query, model, campo, column, value);
                }
            }
            campos = getPrimaryColumns(model.getClass());

            for (Field campo : campos) {
                Column column = campo.getAnnotation(Column.class);
                Object value = campo.get(model);
                boolean write = !column.serial() || (keepSerial && value != null);
                if (write && (value != null || !column.notnull()) && ((column.insert() && list.isEmpty()) || list.contains(column.value()))) {
                    set(query, model, campo, column, value);
                }
            }
            query.tryExecuteInsert((res) -> {
                if (res.next()) {
                    model.fill(res);
                }
            });

        });
        model.executeAfterInsert();
    }

    /**
     * Copies the current row into a model, running the select hooks.
     *
     * @param model the model
     * @param resultSet the result set positioned on a row
     * @throws Exception if a value cannot be read
     */
    public static void select(Model model, ResultSet resultSet) throws Exception {
        model.executeOnSelect();
        model.fill(resultSet);
        ReferenceLoader loader = ReferenceLoader.current();
        if (loader != null) {
            loader.afterLoad(model::executeAfterSelect); // once the references of the rows are in place
        } else {
            model.executeAfterSelect();
        }
    }

    /**
     * Ends a read started with {@link ReferenceLoader#enter()}, turning the errors of loading the references into
     * the {@link SQLException} the reading methods declare.
     *
     * @param loader the loader
     * @param success whether the read succeeded
     * @throws SQLException if a referenced model cannot be read
     */
    static void exitLoader(ReferenceLoader loader, boolean success) throws SQLException {
        try {
            loader.exit(success);
        } catch (SQLException | RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw new SQLException(error);
        }
    }

    /**
     * Reloads a model from the database by primary key.
     *
     * @param model the model
     * @param columns the columns to reload, or none for all
     * @throws Exception if the database operation fails
     */
    public static void refresh(Model model, String... columns) throws Exception {
        model.executeOnRefesh(columns);
        model.executeTransaction((Database database) -> {

            QueryModel query = null;
            if (columns == null || columns.length == 0) {
                query = model.query(model.getClass(), model.getDatabase());
            } else {
                query = model.query();
                query.clearSelects();
                query.select(columns);
            }

            Field[] campos = model.getPrimaryColumns();

            for (Field campo : campos) {
                Column column = campo.getAnnotation(Column.class);
                query.where(column.value(), campo.get(model));
            }
            ReferenceLoader loader = ReferenceLoader.enter();
            boolean success = false;
            try {
                query.tryExecuteSelect((res) -> {
                    if (res.next()) {
                        model.fill(res);
                    }
                });
                success = true;
            } finally {
                exitLoader(loader, success);
            }

        });
        model.executeAfterRefresh(columns);
    }

    /**
     * Updates a model by primary key inside a transaction.
     *
     * @param model the model
     * @param columns the columns to write, or none for every updatable column
     * @return {@code true} if a row was updated
     * @throws Exception if the database operation fails
     */
    public static boolean update(Model model, String... columns) throws Exception {
        long[] res = new long[1];
        model.executeOnUpdate(columns);
        model.executeTransaction((Database database) -> {
            QueryModel query = model.query();

            Field[] campos = model.getNormalColumns();
            List<String> list = new ArrayList();
            if (columns != null) {
                Collections.addAll(list, columns);
            }
            for (Field campo : campos) {
                Column column = campo.getAnnotation(Column.class
                );
                if ((column.update() && list.isEmpty()) || list.contains(column.value())) {
                    set(query, model, campo, column, campo.get(model));
                }
            }
            campos = model.getPrimaryColumns();

            for (Field campo : campos) {
                Column column = campo.getAnnotation(Column.class);
                if ((column.update() && list.isEmpty()) || list.contains(column.value())) {
                    set(query, model, campo, column, campo.get(model));
                }
                query.where(column.value(), campo.get(model));
            }
            res[0] = query.tryExecuteUpdate();

        });
        model.executeAfterUpdate(columns);
        return res[0] > 0;
    }

    /**
     * Deletes a model by primary key inside a transaction.
     *
     * @param model the model
     * @return {@code true} if a row was deleted
     * @throws SQLException if the statement fails
     * @throws Exception if the database operation fails
     */
    public static boolean delete(Model model) throws SQLException, Exception {
        long[] res = new long[1];
        model.executeOnDelete();
        model.executeTransaction((Database database) -> {
            QueryModel query = model.query();
            Field[] primary = model.getPrimaryColumns();

            for (Field key : primary) {
                Column col = key.getAnnotation(Column.class);
                query.where(col.value(), ModelUtil.getQuery(model, key, true));
            }

            res[0] = query.tryExecuteDelete();
        });
        if (res[0] > 0) {
            model.executeAfterDelete();
        }
        return res[0] > 0;
    }

    /**
     * Converts an SQL value and assigns it to a field (errors are logged).
     *
     * @param field the field
     * @param model the model
     * @param stack models already resolved
     * @param value the SQL value
     */
    public static void fill(Field field, Model model, List<Model> stack, Object value) {
        try {
            Class<?> clasee = field.getType();
            boolean primitive = clasee.isPrimitive();
            if (clasee.isArray()) {
                clasee = clasee.getComponentType();
                Cast cast = getCast(clasee);
                if (cast != null) {
                    setField(model, field, cast.sqlToFieldArray(model, stack, field, clasee, value));
                }
            } else if (List.class.isAssignableFrom(clasee)) {
                clasee = field.getAnnotation(Column.class).listType();
                Cast cast = getCast(clasee);
                if (cast != null) {
                    Object d = cast.sqlToFieldArray(model, stack, field, clasee, value);
                    if (d != null) {
                        List list = new ArrayList();
                        Collections.addAll(list, (Object[]) d);
                        d = list;
                    }
                    setField(model, field, d);
                }
            } else {

                Cast cast = getCast(clasee);
                if (cast != null) {
                    Object val = cast.sqlToField(model, stack, field, clasee, value);
                    if (primitive) {
                        if (val != null) {
                            setField(model, field, val);
                        }
                    } else {
                        setField(model, field, val);
                    }
                }
            }
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
    }

    /**
     * Copies the selectable columns present in the current row into a model.
     *
     * @param model the model
     * @param res the result set positioned on a row
     * @param stack models already resolved
     * @throws SQLException if a column cannot be read
     */
    public static void fill(Model model, ResultSet res, List<Model> stack) throws SQLException {

        ResultSetMetaData resultSetMetaData = res.getMetaData();
        Field[] campos = model.getAllColumns(false, false, true, false, false);

        if (resultSetMetaData.getColumnCount() == 1 && SQLite.JDBC.equals(model.getDatabase().getJdbc()) && resultSetMetaData.getColumnLabel(1).equals("last_insert_rowid()")) {
            for (Field campo : campos) {
                String nome = campo.getAnnotation(Column.class
                ).value();
                if (nome.equals("id")) {
                    Long val = res.getLong(1);
                    if (val == 0) {
                        return;
                    }
                    fill(campo, model, stack, val);
                }
            }
            return;
        }
        java.util.Set<String> labels = new java.util.HashSet<>();
        for (int i = 1; i <= resultSetMetaData.getColumnCount(); i++) {
            labels.add(resultSetMetaData.getColumnLabel(i).toLowerCase(java.util.Locale.ROOT));
        }
        for (Field campo : campos) {
            Column column = campo.getAnnotation(Column.class);
            if (!labels.contains(column.value().toLowerCase(java.util.Locale.ROOT))) {
                continue;
            }
            Object val = res.getObject(column.value());
            fill(campo, model, stack, val);
        }

    }

    /**
     * Computes a hash based on which columns are set.
     *
     * @param model the model
     * @return the hash code
     * @deprecated the hash changes when a column is set, so it is not used by {@link Model#hashCode()} any more
     */
    @Deprecated
    public static int hashCode(Model model) {
        Field[] fields = getAllColumns(model.getClass());
        int hash = 0;
        for (Field field : fields) {
            Object value;
            try {
                value = field.get(model);
                if (value != null) {
                    hash += field.hashCode();
                }
            } catch (Exception ex) {
                LogDatabase.printError(ex);
            }
        }
        return hash;
    }

    /**
     * Reads a field without throwing.
     *
     * @param model the model
     * @param field the field
     * @return the value, or {@code null} on error
     */
    public static Object getObject(Model model, Field field) {
        try {
            return field.get(model);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return null;
    }

    /**
     * Returns the table declared with {@link Table}.
     *
     * @param classe the class
     * @return the table name, or {@code null} when the class is not annotated
     */
    public static String getTable(Class classe) {
        Table table = (Table) classe.getAnnotation(Table.class);
        if (table != null) {
            return table.value();
        }
        return null;
    }

    /**
     * Returns the database declared with {@link Table#database()}.
     *
     * @param classe the class
     * @return the database name, or {@code null} when the class is not annotated
     */
    public static String getDatabase(Class classe) {
        Table table = (Table) classe.getAnnotation(Table.class);
        if (table != null) {
            return table.database();
        }
        return null;
    }

    /**
     * Pretty-prints JSON with nulls and without HTML escaping.
     *
     * @param json the JSON
     * @return the formatted text
     */
    public static String toJsonFormatted(JsonElement json) {
        Gson gson = new GsonBuilder()
                .setPrettyPrinting()
                .disableHtmlEscaping()
                .serializeNulls()
                .create();
        return gson.toJson(json);
    }
}
