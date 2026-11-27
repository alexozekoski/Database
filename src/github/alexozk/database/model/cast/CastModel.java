package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonNull;
import github.alexozk.database.Database;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelUtil;
import github.alexozk.database.model.ReferenceLoader;
import github.alexozk.database.model.Serial;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Cast for nested model fields: references ({@link Serial} models with {@code foreignKey} or {@code foreign}/{@code key})
 * are stored as the id, and arrays or lists of references as a JSON array of ids ({@code [1, 2]}); the referenced
 * rows are loaded when the owner is read. Other models are stored as JSON text.
 *
 * @author alexo
 */
public class CastModel extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastModel() {
    }

    @Override
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        if (sqlvalue == null) {
            return null;
        }
        Column col = field.getAnnotation(Column.class);

        Model m = null;
        if (Serial.class.isAssignableFrom(fieldType) && ModelUtil.isForeign(col)) {
            Long id;
            if (Number.class.isInstance(sqlvalue)) {
                id = ((Number) sqlvalue).longValue();
            } else {
                id = Long.parseLong(String.valueOf(sqlvalue).trim());
            }
            return reference(model, field, -1, fieldType, id, stack);
        } else {
            try {
                m = fromStored(fieldType, CastUtil.parseStored(String.valueOf(sqlvalue)).getAsJsonObject());
                stack.add(m);
            } catch (Exception ex) {
                // a column that does not hold a JSON object leaves the field empty, like other unreadable values
                LogDatabase.printError(ex);
            }

        }
        return m;
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        if (obValue == null) {
            return JsonNull.INSTANCE;
        }
        Model value = (Model) obValue;
        if (ModelUtil.isInJson(value)) {
            // reached again through its own references: only the id is written, so the cycle ends here
            Long id = value instanceof Serial ? ((Serial) value).getId() : null;
            if (id == null) {
                return JsonNull.INSTANCE;
            }
            JsonObject reference = new JsonObject();
            reference.addProperty("id", id);
            return reference;
        }
        return value.toJson();
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        Column col = field.getAnnotation(Column.class);
        if (value == null || value.isJsonNull()) {
            return null;
        }
        Model m;

        if (Serial.class.isAssignableFrom(fieldType) && ModelUtil.isForeign(col)) {
            Long id = null;
            if (value.isJsonObject()) {
                m = (Model) field.get(model);
                if (m != null) {
                    m.set(value.getAsJsonObject());
                    stack.add(m);
                    return m;
                }
                JsonElement jsonid = value.getAsJsonObject().get("id");
                id = jsonid == null || jsonid.isJsonNull() ? null : jsonid.getAsLong();
            } else {
                if (col.foreignOnlyObject()) {
                    return null;
                }
                if (value.getAsJsonPrimitive().isNumber()) {
                    id = value.getAsLong();
                }
            }
            m = findOrCreate(fieldType, id, stack, model.getDatabase());
            if (value.isJsonObject() && id == null) {
                m.set(value.getAsJsonObject());

            }
        } else {
            m = findOrCreate(fieldType, null, stack, model.getDatabase());
            m.set(value.getAsJsonObject());
        }
        return m;
    }

    /**
     * The model class of one element: the field type itself, or the element type of an array or list field.
     *
     * @param field the field
     * @param fieldType the type passed by the caller (the element type, or the list type for list fields)
     * @return the model class
     */
    private static Class elementType(Field field, Class fieldType) {
        if (Model.class.isAssignableFrom(fieldType)) {
            return fieldType;
        }
        return field.getType().isArray() ? field.getType().getComponentType() : field.getAnnotation(Column.class).listType();
    }

    /**
     * Whether the elements of the field are references to another table (a model class given in {@code foreignKey}
     * or {@code foreign}/{@code key}), stored as ids, rather than models stored as JSON.
     *
     * @param field the field
     * @param type the model class of one element
     * @return {@code true} for references
     */
    private static boolean references(Field field, Class type) {
        return Serial.class.isAssignableFrom(type) && ModelUtil.isForeign(field.getAnnotation(Column.class));
    }

    /**
     * A model read from JSON text that the library stored: every column is filled, including those with
     * {@code fill = false} ({@code id}, {@code created}, {@code updated}), which only protect a model from client JSON.
     *
     * @param type the model class
     * @param json the stored object
     * @return the model
     * @throws Exception if the model cannot be created
     */
    private static Model fromStored(Class type, JsonObject json) throws Exception {
        Model model = Model.tryNewInstance((Class<? extends Model>) type);
        return model.set(json, false, false, false, false);
    }

    /**
     * Converts a JSON array from a client into an array of models. For references, a plain id is accepted only when
     * {@code foreignOnlyObject = false} (it loads that row); by default it is ignored, as for a single reference, and
     * an array made only of ignored ids gives {@code null}.
     */
    @Override
    public Object jsonArrayToFieldArray(Model model, List<Model> stack, Field field, Class fieldType, JsonElement values) throws Exception {
        Class type = elementType(field, fieldType);
        if (values == null || values.isJsonNull() || !references(field, type)) {
            return super.jsonArrayToFieldArray(model, stack, field, type, values);
        }
        com.google.gson.JsonArray items = values.isJsonArray() ? values.getAsJsonArray() : new com.google.gson.JsonArray();
        if (!values.isJsonArray()) {
            items.add(values);
        }
        boolean onlyObjects = field.getAnnotation(Column.class).foreignOnlyObject();
        List<Object> accepted = new java.util.ArrayList<>();
        int ignored = 0;
        for (JsonElement item : items) {
            if (item == null || item.isJsonNull()) {
                accepted.add(null);
            } else if (item.isJsonPrimitive() && onlyObjects) {
                ignored++;
            } else if (item.isJsonPrimitive() || item.isJsonObject()) {
                accepted.add(jsonToField(model, stack, field, type, item));
            } else {
                ignored++;
            }
        }
        if (ignored > 0 && accepted.stream().allMatch(java.util.Objects::isNull)) {
            return null;
        }
        Object array = java.lang.reflect.Array.newInstance(type, accepted.size());
        for (int i = 0; i < accepted.size(); i++) {
            java.lang.reflect.Array.set(array, i, accepted.get(i));
        }
        return array;
    }

    /**
     * Stores an array or list of references as a JSON array of their ids ({@code [1, 2]}); {@code null} elements stay
     * {@code null}, and {@code foreignInsert}/{@code foreignUpdate} apply to each element as they do to a single
     * reference. Models that are not references are stored as JSON, as before.
     */
    @Override
    public Object fieldArrayToSql(Model model, Field field, Class fieldType, Object arrayValues, boolean where) throws Exception {
        Class type = elementType(field, fieldType);
        if (arrayValues == null || !references(field, type)) {
            return super.fieldArrayToSql(model, field, type, arrayValues, where);
        }
        Object[] values = arrayValues instanceof List ? ((List) arrayValues).toArray() : (Object[]) arrayValues;
        com.google.gson.JsonArray ids = new com.google.gson.JsonArray(values.length);
        for (Object value : values) {
            Object id = value == null ? null : fieldToSql(model, field, type, value, where);
            if (id == null) {
                ids.add(JsonNull.INSTANCE);
            } else {
                ids.add((Long) id);
            }
        }
        return ids.toString();
    }

    /**
     * Reads an array or list of references: each id is loaded like a single reference. Arrays written by older
     * versions, with the whole object of each element, are read through the {@code id} of each object.
     */
    @Override
    public Object sqlToFieldArray(Model model, List<Model> stack, Field field, Class fieldType, Object sqlValue) throws Exception {
        Class type = elementType(field, fieldType);
        if (sqlValue == null) {
            return null;
        }
        if (!references(field, type)) {
            return storedModels(type, sqlValue);
        }
        JsonElement json;
        try {
            json = sqlValue instanceof String ? CastUtil.parseStored((String) sqlValue) : new com.google.gson.JsonPrimitive(((Number) sqlValue).longValue());
        } catch (Exception unreadable) {
            LogDatabase.printWarning(unreadable);
            return null;
        }
        com.google.gson.JsonArray items = new com.google.gson.JsonArray();
        if (json.isJsonArray()) {
            items = json.getAsJsonArray();
        } else if (!json.isJsonNull()) {
            items.add(json);
        }
        Object array = java.lang.reflect.Array.newInstance(type, items.size());
        for (int i = 0; i < items.size(); i++) {
            JsonElement item = items.get(i);
            Object element = null;
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isNumber()) {
                element = reference(model, field, i, type, item.getAsLong(), stack);
            } else if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                try {
                    element = reference(model, field, i, type, Long.parseLong(item.getAsString().trim()), stack);
                } catch (NumberFormatException notAnId) {
                    element = null;
                }
            } else if (item.isJsonObject()) {
                JsonElement id = item.getAsJsonObject().get("id");
                if (id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isNumber()) {
                    element = reference(model, field, i, type, id.getAsLong(), stack);
                } else {
                    Model copy = findOrCreate(type, null, stack, model.getDatabase());
                    copy.set(item.getAsJsonObject());
                    element = copy;
                }
            }
            java.lang.reflect.Array.set(array, i, element);
        }
        return array;
    }

    /**
     * Reads an array or list of models that are not references, stored as a JSON array of objects; each one gets
     * every column back (see {@link #fromStored(Class, JsonObject)}).
     *
     * @param type the model class
     * @param sqlValue the stored text
     * @return the array, or {@code null} when the text is not a JSON array
     * @throws Exception if a model cannot be created
     */
    private static Object storedModels(Class type, Object sqlValue) throws Exception {
        JsonElement json;
        try {
            json = CastUtil.parseStored(String.valueOf(sqlValue));
        } catch (Exception unreadable) {
            LogDatabase.printWarning(unreadable);
            return null;
        }
        com.google.gson.JsonArray items = new com.google.gson.JsonArray();
        if (json.isJsonArray()) {
            items = json.getAsJsonArray();
        } else if (json.isJsonObject()) {
            items.add(json);
        }
        Object array = java.lang.reflect.Array.newInstance(type, items.size());
        for (int i = 0; i < items.size(); i++) {
            JsonElement item = items.get(i);
            java.lang.reflect.Array.set(array, i, item != null && item.isJsonObject() ? fromStored(type, item.getAsJsonObject()) : null);
        }
        return array;
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        if (Serial.class.isAssignableFrom(fieldType) && ModelUtil.isForeign(field.getAnnotation(Column.class))) {
            return arrayOrList(field, database.getDialect().bigint(), database);
        } else {
            return arrayOrList(field, database.getDialect().text(), database);
        }
    }

    @Override
    public Object fieldToSql(Model model, Field field, Class fieldType, Object obValue, boolean where) throws Exception {
        if (obValue == null) {
            return null;
        }
        Column column = field.getAnnotation(Column.class);
        if (Serial.class.isAssignableFrom(fieldType)) {
            Model related = (Model) obValue;
            if (related.getDatabase() == null) {
                related.setDatabase(model.getDatabase()); // same connection, so it joins the owner's transaction
            }
            Long id = ((Serial) obValue).getId();
            if (id == null) {
                if (column.foreignInsert()) {
                    related.tryInsert(); // a failure aborts the owner's insert instead of storing NULL
                    return ((Serial) obValue).getId();
                }
            } else {
                if (column.foreignUpdate()) {
                    related.trySave();
                    return ((Serial) obValue).getId();
                }
            }
        }
        return Serial.class.isAssignableFrom(fieldType) && ModelUtil.isForeign(column) ? ((Serial) obValue).getId() : ((Model) obValue).toJsonString(true);
    }

    /**
     * The model of a reference read from the database. Inside a read ({@link ReferenceLoader}) the model already read
     * with that id is returned, or the reference is noted and loaded after the rows (the field gets it then, and
     * {@code null} is returned now); outside a read it is loaded at once.
     *
     * @param model the model that holds the reference
     * @param field the field
     * @param index the position in an array or list field, or {@code -1}
     * @param type the referenced class
     * @param id the referenced id
     * @param stack models already resolved, for a load outside a read
     * @return the model, or {@code null} when it will be put in place later
     * @throws Exception if the model cannot be loaded
     */
    private static Model reference(Model model, Field field, int index, Class type, Long id, List<Model> stack) throws Exception {
        ReferenceLoader loader = ReferenceLoader.current();
        if (loader == null) {
            return findOrCreate(type, id, stack, model.getDatabase());
        }
        Model known = loader.known(type, id);
        if (known == null) {
            loader.defer(model, field, index, type, id);
        }
        return known;
    }

    /**
     * Returns the model with the id from the list, otherwise loads it from the database. When there is no row with
     * that id, the model returned only has the id, so saving its owner keeps the reference; without an id an empty
     * model is created.
     *
     * @param classe the model class
     * @param id the id, or {@code null}
     * @param list models already resolved; the result is added to it
     * @param database the database
     * @return the model
     * @throws Exception if the model cannot be loaded
     */
    public static Model findOrCreate(Class<? extends Serial> classe, Long id, List<Model> list, Database database) throws Exception {
        Model model = null;
        if (id != null) {
            model = find(classe, id, list);
            if (model == null) {
                model = Model.query((Class<? extends Model>) classe, database).get(id);
                if (model == null) {
                    model = Model.newInstance((Class<? extends Model>) classe, database);
                    ((Serial) model).setId(id);
                }
                list.add(model);
                return model;
            }
        }

        if (model == null) {
            model = Model.newInstance((Class<? extends Model>) classe, database);
            list.add(model);
        }
        return model;
    }

    /**
     * Finds a model with the id in a list.
     *
     * @param classe the model class
     * @param id the id
     * @param list the models
     * @return the model, or {@code null}
     */
    public static Model find(Class<? extends Serial> classe, Long id, List<Model> list) {
        for (Model model : list) {
            if (classe.isInstance(model) && ((Serial) model).equals(id)) {
                return model;
            }
        }
        return null;
    }

}
