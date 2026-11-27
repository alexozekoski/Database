package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import github.alexozk.database.Database;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.util.Date;
import java.util.List;

/**
 * Cast for {@link java.util.Date} fields.
 *
 * @author alexo
 */
public class CastDateUtil extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastDateUtil() {
    }

    @Override
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        Date value = CastUtil.toDateUtil(sqlvalue);
        return value == null ? null : new Date(value.getTime());
    }

    @Override
    public Object fieldToSql(Model model, Field field, Class fieldType, Object obValue, boolean where) throws Exception {
        // bound as a TIMESTAMP so the time of day is kept (java.sql.Date would drop it)
        return obValue == null ? null : new java.sql.Timestamp(((Date) obValue).getTime());
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return CastUtil.toJson((Date) obValue);
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        return CastUtil.jsonDateUtil(value);
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        return arrayOrList(field, database.getDialect().datetime(), database);
    }

}
