package github.alexozk.database;

/**
 * Callback that receives the error of a non-throwing operation such as
 * {@link Database#executeTransaction(DatabaseTransaction, DatabaseException)}.
 *
 * @author alexo
 */
public interface DatabaseException {
    /**
     * Handles the error.
     *
     * @param ex the exception that was caught
     */
    public void run(Exception ex);
}
