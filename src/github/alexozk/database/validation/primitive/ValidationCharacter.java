package github.alexozk.database.validation.primitive;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Rules for a {@code char}/{@link Character} field.
 *
 * @author alexozekoski
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface ValidationCharacter {

    /**
     * Minimum character (inclusive).
     *
     * @return the minimum
     */
    public char min() default Character.MIN_VALUE;

    /**
     * Maximum character (inclusive).
     *
     * @return the maximum
     */
    public char max() default Character.MAX_VALUE;

    /**
     * Accepted characters; empty for any.
     *
     * @return the characters
     */
    public char[] value() default {};

}
