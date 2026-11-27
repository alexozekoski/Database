package github.alexozk.database;

/**
 * Receives every SQL statement executed by any connection; register it in {@link Database#DEFAULT_LISTENER}.
 *
 * @author alexo
 */
public interface DatabaseListener {

    /**
     * Called before a statement is executed.
     *
     * @param query the SQL text (with parameters, as formatted by the driver or the library)
     * @param database the connection that runs it
     */
    public void query(String query, Database database);
}
