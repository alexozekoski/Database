package github.alexozk.database.validation;

import github.alexozk.database.LogDatabase;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.validation.primitive.ValidationCustom;
import java.lang.reflect.Field;

/**
 * Runs the rules listed in {@link github.alexozk.database.validation.primitive.ValidationCustom}. A rule that throws,
 * or that cannot be created (it needs a public constructor without arguments), makes the value invalid
 * ({@link Invalid#CODE_INVALID_VALUE}) instead of letting it pass, and the cause is printed with
 * {@link LogDatabase#warn(String)}.
 *
 * @author alexo
 */
public class CustomValidation implements Validation{

    /**
     * Creates the validation; models run it from {@code validate()}.
     */
    public CustomValidation() {
    }

    @Override
    public void valid(Model model, Field field, Column column, Object value, Validator validator) {
        ValidationCustom vc = field.getAnnotation(ValidationCustom.class);
        if(vc != null){
            for (Class<? extends Validation> val : vc.value()) {
                try {
                    Validation validation = val.getDeclaredConstructor().newInstance();
                    validation.valid(model, field, column, value, validator);
                } catch (Exception ex) {
                    // fail closed: a broken rule must not accept the value; the details stay out of the error JSON
                    validator.addInvalid(Invalid.CODE_INVALID_VALUE, "Validation rule " + val.getSimpleName() + " failed");
                    Throwable cause = ex instanceof java.lang.reflect.InvocationTargetException && ex.getCause() != null
                            ? ex.getCause() : ex;
                    LogDatabase.warn("validation rule " + val.getName() + " on " + field.getDeclaringClass().getSimpleName()
                            + "." + field.getName() + " failed: " + cause);
                    LogDatabase.printError(ex);
                }
            }
        }
    }
    
}
