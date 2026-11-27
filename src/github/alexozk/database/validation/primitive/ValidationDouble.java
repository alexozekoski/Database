package github.alexozk.database.validation.primitive;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Rules for a {@code double}/{@link Double} field.
 *
 * @author alexozekoski
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface ValidationDouble {

    /**
     * Minimum value (inclusive); by default any value.
     *
     * @return the minimum
     */
    public double min() default -Double.MAX_VALUE;

    /**
     * Maximum value (inclusive).
     *
     * @return the maximum
     */
    public double max() default Double.MAX_VALUE;

    /**
     * Accepted values; empty for any.
     *
     * @return the values
     */
    public double[] value() default {};

}
