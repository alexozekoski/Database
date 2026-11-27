package github.alexozk.database.validation;

import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import static github.alexozk.database.validation.Invalid.INVALID_VALUE;
import github.alexozk.database.validation.primitive.ValidationBoolean;
import java.lang.reflect.Field;

/**
 * Applies {@link github.alexozk.database.validation.primitive.ValidationBoolean} to {@code Boolean} values.
 *
 * @author alexo
 */
public class BooleanValidation implements Validation {

    /**
     * Creates the validation; models run it from {@code validate()}.
     */
    public BooleanValidation() {
    }

    @Override
    public void valid(Model model, Field field, Column column, Object value, Validator validator) {
        ValidationBoolean vs = field.getAnnotation(ValidationBoolean.class);
        if (vs == null || value == null || !(value instanceof Boolean)) {
            return;
        }
        boolean valueBol = (boolean) value;
        if (valueBol != vs.value()) {
            validator.addInvalid(INVALID_VALUE);
        }

    }

}
