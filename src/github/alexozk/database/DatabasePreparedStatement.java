package github.alexozk.database;

import java.sql.PreparedStatement;

/**
 * Code that executes an already prepared and bound {@link PreparedStatement}.
 *
 * @author alexo
 */
public interface DatabasePreparedStatement {
    /**
     * Executes the statement.
     *
     * @param prepareStatement the prepared and bound statement
     * @throws Exception on failure
     */
    public void run(PreparedStatement prepareStatement) throws Exception;
}
