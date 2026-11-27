package github.alexozk.database.validation.primitive;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Rules for a {@code long}/{@link Long} field, with optional size limits such as {@code "10m"}.
 *
 * @author alexozekoski
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface ValidationLong {

    /**
     * Minimum value (inclusive).
     *
     * @return the minimum
     */
    public long min() default Long.MIN_VALUE;

    /**
     * Maximum value (inclusive).
     *
     * @return the maximum
     */
    public long max() default Long.MAX_VALUE;

    /**
     * Accepted values; empty for any.
     *
     * @return the values
     */
    public long[] value() default {};
    
    /**
     * Minimum size with a {@code b}, {@code k}, {@code m} or {@code g} suffix; empty for none.
     *
     * @return the size
     */
    public String minVolume() default "";
    
    /**
     * Maximum size with a {@code b}, {@code k}, {@code m} or {@code g} suffix; empty for none.
     *
     * @return the size
     */
    public String maxVolume() default "";

}
