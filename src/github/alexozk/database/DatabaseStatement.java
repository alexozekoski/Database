package github.alexozk.database;

import java.sql.Statement;

/**
 * Code that executes SQL through a plain {@link Statement}.
 *
 * @author alexo
 */
public interface DatabaseStatement {
    /**
     * Executes SQL with the statement.
     *
     * @param statement the statement
     * @throws Exception on failure
     */
    public void run(Statement statement) throws Exception;
}
