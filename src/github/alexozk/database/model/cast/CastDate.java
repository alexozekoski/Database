package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import github.alexozk.database.Database;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.sql.Date;
import java.util.List;

/**
 * Cast for {@link java.sql.Date} fields.
 *
 * @author alexo
 */
public class CastDate extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastDate() {
    }

    @Override
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        return CastUtil.toDate(sqlvalue);
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return CastUtil.toJson((Date)obValue);
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        return CastUtil.jsonDate(value);
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        return arrayOrList(field, database.getDialect().date(), database);
    }

}
