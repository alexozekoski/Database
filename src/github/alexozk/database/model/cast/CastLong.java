package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.Database;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Cast for {@code long}/{@link Long} fields.
 *
 * @author alexo
 */
public class CastLong extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastLong() {
    }

    @Override
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        if (sqlvalue == null) {
            return null;
        }
        if (Number.class.isInstance(sqlvalue)) {
            return ((Number) sqlvalue).longValue();
        }
        if (java.util.Date.class.isInstance(sqlvalue)) {
            return ((java.util.Date) sqlvalue).getTime();
        }
        if (String.class.isInstance(sqlvalue)) {
            return Long.parseLong((String) sqlvalue);
        }
        return null;
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return obValue == null ? JsonNull.INSTANCE : new JsonPrimitive((long) obValue);
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        if (value.isJsonNull()) {
            return null;
        }
        try {
            // exact: a fraction or a value outside the range becomes null instead of being truncated or wrapped
            return value.getAsBigDecimal().longValueExact();
        } catch (Exception ex) {
            LogDatabase.printWarning(ex);
            return null;
        }
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        return arrayOrList(field, database.getDialect().bigint(), database);
    }

}
