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
 * Cast for {@code boolean}/{@link Boolean} fields; numbers (1/0) and text ({@link #parseText(String)}) are accepted
 * from SQL and JSON.
 *
 * @author alexo
 */
public class CastBoolean extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastBoolean() {
    }

    @Override
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        if (sqlvalue == null) {
            return null;
        }
        if (Boolean.class.isInstance(sqlvalue)) {
            return (boolean) sqlvalue;
        }
        if (Number.class.isInstance(sqlvalue)) {
            return ((Number) sqlvalue).longValue() == 1;
        }
        if (String.class.isInstance(sqlvalue)) {
            return parseText((String) sqlvalue);
        }
        return null;
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return obValue == null ? JsonNull.INSTANCE : new JsonPrimitive((boolean) obValue);
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        if (value.isJsonNull()) {
            return null;
        }
        if (!value.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive primitive = value.getAsJsonPrimitive();
        // true/false, 1/0 and the same words accepted from text columns
        return primitive.isBoolean() ? primitive.getAsBoolean() : parseText(primitive.getAsString());
    }

    /**
     * Reads a boolean written as text: {@code true/t/1/yes/y/on} and {@code false/f/0/no/n/off}, case-insensitive
     * (PostgreSQL writes booleans as {@code t}/{@code f} in text columns). Anything else is {@code null}.
     *
     * @param text the text
     * @return the boolean, or {@code null}
     */
    public static Boolean parseText(String text) {
        switch (text.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "true":
            case "t":
            case "1":
            case "yes":
            case "y":
            case "on":
                return Boolean.TRUE;
            case "false":
            case "f":
            case "0":
            case "no":
            case "n":
            case "off":
                return Boolean.FALSE;
            default:
                LogDatabase.printWarning(new IllegalArgumentException("Not a boolean: " + text));
                return null;
        }
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        return arrayOrList(field, database.getDialect().booleano(), database);
    }

}
