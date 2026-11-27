package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.Database;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Cast for {@code double}/{@link Double} fields.
 *
 * @author alexo
 */
public class CastDouble extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastDouble() {
    }

    @Override
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        if (sqlvalue == null) {
            return null;
        }
        if (Number.class.isInstance(sqlvalue)) {
            return ((Number) sqlvalue).doubleValue();
        }
        if (String.class.isInstance(sqlvalue)) {
            return Double.parseDouble((String) sqlvalue);
        }
        return null;
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return obValue == null ? JsonNull.INSTANCE : new JsonPrimitive((double) obValue);
    }

    @Override
    public Double jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        if (value.isJsonNull()) {
            return null;
        }
        try {
            return value.getAsDouble();
        } catch (Exception ex) {
            LogDatabase.printWarning(ex);
            return null;
        }
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        Column column = field.getAnnotation(Column.class);
        if (column.numeric() > 0 || column.decimal() > 0) {
            int digits = column.numeric() > 0 ? column.numeric() : 10;
            int scale = column.decimal() >= 0 ? Math.min(column.decimal(), digits) : Math.min(4, digits);
            return database.getDialect().decimal(digits, scale);
        }
        return arrayOrList(field, database.getDialect().doublePrecision(), database);
    }

}
