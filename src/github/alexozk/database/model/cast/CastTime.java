package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import github.alexozk.database.Database;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.sql.Time;
import java.util.List;

/**
 * Cast for {@link java.sql.Time} fields ({@code HH:mm} in JSON).
 *
 * @author alexo
 */
public class CastTime extends CastPrimitive{

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastTime() {
    }

    @Override
    public Time sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        return CastUtil.toTime(sqlvalue);
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return CastUtil.toJsonTime((Time)obValue);
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        return CastUtil.jsonTime(value);
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        return arrayOrList(field, database.getDialect().time(), database);
    }
}
