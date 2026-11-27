package github.alexozk.database.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the table of a model class.
 *
 * <pre>{@code
 * @Table("users")
 * public class User extends ModelSerial<User> { ... }
 * }</pre>
 *
 * @author Usuario
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Table
{
    /**
     * Table name.
     *
     * @return the table name
     */
    public String value() default "";
    
    /**
     * Reserved for table-level index definitions.
     *
     * @return the index definition
     */
    public String index() default "";
    
    /**
     * Optional database (schema) name of the table.
     *
     * @return the database name
     */
    public String database() default "";
}
