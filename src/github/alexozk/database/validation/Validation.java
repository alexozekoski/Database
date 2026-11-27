package github.alexozk.database.validation;

import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;

/**
 * A validation rule applied to every validated column of a model.
 *
 * <p>Rules are registered globally in {@link Validator#VALIDATIONS} or per field with
 * {@link github.alexozk.database.validation.primitive.ValidationCustom}; they report problems with
 * {@link Validator#addInvalid(int, String)}.</p>
 *
 * @param <T> the model type
 * @param <C> the value type
 *
 * @author alexo
 */
public interface Validation<T extends Model, C> {

    /**
     * Checks one value.
     *
     * @param model the model being validated
     * @param field the field
     * @param column the column annotation
     * @param value the value (each element for arrays and lists)
     * @param validator collects the errors
     */
    public void valid(T model, Field field, Column column, C value, Validator validator);
}
