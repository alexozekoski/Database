package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import github.alexozk.database.Database;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Cast for Gson {@code JsonElement}, {@code JsonObject} and {@code JsonArray} fields, stored as JSON text.
 *
 * @author alexo
 */
public class CastJson extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastJson() {
    }

    @Override
    public JsonElement sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        if (sqlvalue != null && String.class.isInstance(sqlvalue)) {
            return CastUtil.parseStored((java.lang.String) sqlvalue);
        }
        return null;
    }

    @Override
    public Object fieldToSql(Model model, Field field, Class fieldType, Object obValue, boolean where) throws Exception {
        if (where) {
            return obValue != null ? ((JsonElement) obValue).getAsString() : null;
        }
        return obValue != null ? obValue.toString() : null;
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return obValue != null ? (JsonElement) obValue : JsonNull.INSTANCE;
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        if(value ==  null || value.isJsonNull()){
            return null;
        }
        return value;
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        return arrayOrList(field, database.getDialect().text(), database);
    }

}
