package github.alexozk.database.validation.primitive;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Requires a {@code Boolean} field to have a specific value (for example accepted terms).
 *
 * @author alexozekoski
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface ValidationBoolean {

    /**
     * The only accepted value.
     *
     * @return the value
     */
    public boolean value() default false;

}
