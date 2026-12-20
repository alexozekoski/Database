package github.alexozk.database;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;

/**
 * Pool that grows on demand up to {@code max} connections and closes idle ones above {@code min}.
 *
 * <p>Borrow a connection with {@link #allocateNextDatabase()} and always give it back with
 * {@link #releaseDatabase(SynchronizedDatabase)}. When every connection is busy and the pool is full, the
 * least-used connection is shared.</p>
 *
 * <pre>{@code
 * SynchronizedDatabase db = pool.allocateNextDatabase();
 * try {
 *     db.executeAsJson("SELECT 1");
 * } finally {
 *     pool.releaseDatabase(db);
 * }
 * }</pre>
 *
 * @author alexo
 */
public class PoolDynamicDatabase {

    /** Conventional session attribute name for a borrowed connection: {@value}. */
    public static final String SESSION = "database";

    /** The open connections. */
    private final List<DatabaseUse> databases;
    /** Connections kept open when idle. */
    private int min;
    /** Maximum number of connections. */
    private int max;
    /** Connection configuration for new connections (see {@link Database#create(JsonObject)}). */
    private final JsonObject config;
    /** Pool name; new connections are named {@code <name>-<id>}. */
    private String name;

    /**
     * Returns the pool name.
     *
     * @return the name
     */
    public String getName() {
        return name;
    }

    /**
     * Sets the pool name (prefix of the application name of new connections).
     *
     * @param name the name
     */
    public void setName(String name) {
        this.name = name;
    }

    /** A pooled connection and how many callers are using it. */
    class DatabaseUse {

        /**
         * Creates an entry for a database that is not in use.
         */
        DatabaseUse() {
        }

        /** Identifier within the pool, part of the connection name. */
        int id = 0;
        /** How many callers hold the connection. */
        int inUse = 0;
        /** The connection. */
        SynchronizedDatabase database;
    }

    /**
     * Creates an empty pool; connections are opened on demand.
     *
     * @param name pool name
     * @param min connections kept open when idle
     * @param max maximum number of connections
     * @param config connection configuration (see {@link Database#create(JsonObject)})
     */
    public PoolDynamicDatabase(String name, int min, int max, JsonObject config) {
        this.min = min;
        this.max = max;
        this.config = config;
        this.name = name;
        databases = new ArrayList<>(max);

    }

    /**
     * Borrows a connection, opening a new one while all are busy and the pool is not full. When the pool is full
     * or the server refuses a new connection, the least used connection is shared.
     *
     * @return a connection, or {@code null} when the pool is empty and no connection could be opened
     */
    public synchronized SynchronizedDatabase allocateNextDatabase() {
        DatabaseUse du;
        if (databases.isEmpty()) {
            du = createDatabase();
            if (du != null) {
                databases.add(du);
            }
        } else {
            int min = databases.get(0).inUse;
            int p = 0;
            for (int i = 0; i < databases.size(); i++) {
                DatabaseUse d = databases.get(i);
                if (d.inUse < min) {
                    min = d.inUse;
                    p = i;
                }
            }
            du = null;
            if (min > 0 && databases.size() < max) {
                du = createDatabase();
                if (du != null) {
                    databases.add(du);
                }
            }
            if (du == null) {
                // full, or the server refused a new connection: share the least used one
                du = databases.get(p);
            }
        }
        if (du == null) {
            return null;
        }
        du.inUse++;
        return du.database;
    }

    /**
     * Gives a borrowed connection back; idle connections above {@code min} are closed and removed.
     *
     * <p>Do not use the connection after giving it back. A removed connection is closed with
     * {@link Database#disconnect()}, so it is not reopened automatically: a statement on it (from a model that kept
     * it, or from another borrower after it was given back twice) fails with an {@link java.sql.SQLException} instead
     * of opening a connection outside the pool that nobody would close.</p>
     *
     * @param database the connection returned by {@link #allocateNextDatabase()}
     * @return how many borrowers still use it, or {@code -1} when it does not belong to the pool
     */
    public synchronized int releaseDatabase(SynchronizedDatabase database) {
        if (database == null) {
            return -1;
        }
        for (DatabaseUse du : databases) {
            if (du.database.equals(database)) {
                if (du.inUse > 0) {
                    du.inUse--;
                }
                int inUse = du.inUse;
                if (inUse == 0 && databases.size() > min) {
                    database.disconnect();
                    databases.remove(du);
                }
                return inUse;
            }
        }
        return -1;
    }

    /**
     * Opens a new connection with the lowest free id.
     *
     * @return the new entry, or {@code null} when the connection fails
     */
    private DatabaseUse createDatabase() {
        int id = 1;
        List<Integer> ids = new ArrayList<>(databases.size());
        for (DatabaseUse du : databases) {
            ids.add(du.id);
        }
        while (ids.contains(id)) {
            id++;
        }
        SynchronizedDatabase database = new SynchronizedDatabase(Database.create(config));
        database.setApplicationName(getName() + "-" + id);
        if (database.connect()) {
            DatabaseUse du = new DatabaseUse();
            du.database = database;
            du.id = id;
            return du;
        }

        return null;
    }

    /**
     * Returns the number of connections kept open when idle.
     *
     * @return the minimum
     */
    public int getMin() {
        return min;
    }

    /**
     * Sets the number of connections kept open when idle.
     *
     * @param min the minimum
     */
    public void setMin(int min) {
        this.min = min;
    }

    /**
     * Returns the maximum number of connections.
     *
     * @return the maximum
     */
    public int getMax() {
        return max;
    }

    /**
     * Sets the maximum number of connections.
     *
     * @param max the maximum
     */
    public void setMax(int max) {
        this.max = max;
    }

}
