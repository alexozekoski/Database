package github.alexozk.database.validation;

import com.google.gson.JsonPrimitive;
import github.alexozk.database.validation.primitive.ValidationString;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import static github.alexozk.database.validation.Invalid.CODE_MAX_LENGTH;
import static github.alexozk.database.validation.Invalid.CODE_MIN_LENGTH;
import static github.alexozk.database.validation.Invalid.INVALID_VALUE;
import static github.alexozk.database.validation.Invalid.NOT_EXISTS;
import java.lang.reflect.Field;

/**
 * Applies {@link github.alexozk.database.validation.primitive.ValidationString} to {@code String} values.
 *
 * @author alexo
 */
public class StringValidation implements Validation {

    /**
     * Creates the validation; models run it from {@code validate()}.
     */
    public StringValidation() {
    }

    @Override
    public void valid(Model model, Field field, Column column, Object value, Validator validator) {
        ValidationString vs = field.getAnnotation(ValidationString.class);
        if (vs == null || value == null || !(value instanceof String)) {
            return;
        }
        String string = (String) value;
        if (vs.min() > 0 && string.length() < vs.min()) {
            validator.addInvalid(CODE_MIN_LENGTH, "Min length " + vs.min(), new JsonPrimitive(vs.min()));
        }

        if (vs.max() > 0 && string.length() > vs.max()) {
            validator.addInvalid(CODE_MAX_LENGTH, "Max length " + vs.max(), new JsonPrimitive(vs.max()));
        }

        if (vs.regexp().length != 0 && !matches(string, vs.regexp())) {
            validator.addInvalid(INVALID_VALUE);
        }

        if (vs.value().length > 0) {
            boolean ok = false;
            for (String v : vs.value()) {
                if (string.equals(v)) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                validator.addInvalid(NOT_EXISTS);
            }
        }

    }
    
    /**
     * Returns whether the value matches at least one regular expression.
     *
     * @param value the text
     * @param values the regular expressions
     * @return {@code true} on the first match
     */
    public boolean matches(String value, String[] values){
        for (String str : values) {
            if(value.matches(str)){
                return true;
            }
        }
        return false;
    }

}
