package github.alexozk.database.validation.primitive;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Rules for a {@code String} field.
 *
 * <pre>{@code
 * @Column("username")
 * @ValidationString(min = 3, max = 20, regexp = "[a-z0-9_]+")
 * public String username;
 * }</pre>
 *
 * @author alexozekoski
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface ValidationString {

    /**
     * Regular expressions; the value must match at least one.
     *
     * @return the expressions
     */
    public String[] regexp() default {};

    /**
     * Minimum length; {@code -1} for none.
     *
     * @return the length
     */
    public int min() default -1;

    /**
     * Maximum length; {@code -1} for none.
     *
     * @return the length
     */
    public int max() default -1;

    /**
     * Accepted values; empty for any.
     *
     * @return the values
     */
    public String[] value() default {};

}
