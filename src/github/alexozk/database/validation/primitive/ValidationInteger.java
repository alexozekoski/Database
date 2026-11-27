package github.alexozk.database.validation.primitive;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Rules for an {@code int}/{@link Integer} field.
 *
 * @author alexozekoski
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface ValidationInteger {

    /**
     * Minimum value (inclusive).
     *
     * @return the minimum
     */
    public int min() default Integer.MIN_VALUE;

    /**
     * Maximum value (inclusive).
     *
     * @return the maximum
     */
    public int max() default Integer.MAX_VALUE;

    /**
     * Accepted values; empty for any.
     *
     * @return the values
     */
    public int[] value() default {};

}
