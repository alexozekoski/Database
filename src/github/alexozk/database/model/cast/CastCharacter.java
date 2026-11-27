package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.Database;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Cast for {@code char}/{@link Character} fields.
 *
 * @author alexo
 */
public class CastCharacter extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastCharacter() {
    }

    @Override
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        if (sqlvalue == null) {
            return null;
        }
        if (String.class.isInstance(sqlvalue)) {
            String str = (String) sqlvalue;
            return str.isEmpty() ? null : str.charAt(0);
        }
        if (sqlvalue instanceof Character) {
            return sqlvalue;
        }
        return null;
    }

    /**
     * The character as SQL; {@code '\u0000'} (the value of a {@code char} field never set) is stored as
     * {@code NULL}, since PostgreSQL refuses that character in text and reading {@code NULL} back leaves it as it was.
     */
    @Override
    public Object fieldToSql(Model model, Field field, Class fieldType, Object obValue, boolean where) throws Exception {
        if (obValue instanceof Character && (Character) obValue == '\u0000') {
            return null;
        }
        return obValue;
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return obValue == null ? JsonNull.INSTANCE : new JsonPrimitive((Character)obValue);
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        if (value.isJsonNull()) {
            return null;
        }
        return value.getAsCharacter();
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
         return arrayOrList(field, database.getDialect().character(1), database);
    }

}
