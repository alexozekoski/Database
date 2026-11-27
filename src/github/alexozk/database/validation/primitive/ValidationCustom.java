package github.alexozk.database.validation.primitive;

import github.alexozk.database.validation.Validation;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Applies custom {@link Validation} classes to a field; each needs a public no-argument constructor.
 *
 * @author alexozekoski
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface ValidationCustom {

    /**
     * The rules to apply.
     *
     * @return the rule classes
     */
    public Class<? extends Validation>[] value();

}
