package github.alexozk.database;

import java.sql.ResultSet;

/**
 * Code that reads a {@link ResultSet}; the library closes it afterwards.
 *
 * @author alexo
 */
public interface DatabaseResultset {
    /**
     * Reads the result set.
     *
     * @param resultSet the open result set (may be {@code null} for statements without generated keys)
     * @throws Exception on failure
     */
    public void run(ResultSet resultSet) throws Exception;
}
