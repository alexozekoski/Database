package github.alexozk.database;

/**
 * A block of work executed by {@link Database#executeTransaction(DatabaseTransaction)}.
 *
 * @author alexo
 */
public interface DatabaseTransaction {
    /**
     * Runs the work.
     *
     * @param database the database running the transaction; use it for every statement of the block
     * @throws Exception to roll the transaction back
     */
    public void run(Database database) throws Exception;
}
