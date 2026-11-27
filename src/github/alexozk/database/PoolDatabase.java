package github.alexozk.database;

import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

/**
 * Fixed-size pool: opens all connections up front and hands them out in round-robin order.
 *
 * <pre>{@code
 * PoolDatabase pool = new PoolDatabase("api", 5, config);
 * SynchronizedDatabase db = pool.getNextDatabase();
 * }</pre>
 *
 * @author alexo
 */
public class PoolDatabase {

    /** The pooled connections. */
    private final List<SynchronizedDatabase> databases;
    /** Pool name, used as the application name of its connections. */
    private String name;
    /** Number of connections handed out, used to rotate through the pool. */
    private long gets = 0;

    /**
     * Creates and connects the pool.
     *
     * @param name pool name, used as application name prefix
     * @param size number of connections
     * @param config connection configuration (see {@link Database#create(JsonObject)})
     */
    public PoolDatabase(String name, int size, JsonObject config) {
        this(name, size, config, null);
    }

    /**
     * Creates and connects the pool with extra driver properties.
     *
     * @param name pool name, used as application name prefix
     * @param size number of connections
     * @param config connection configuration (see {@link Database#create(JsonObject)})
     * @param props driver properties, or {@code null}
     */
    public PoolDatabase(String name, int size, JsonObject config, Properties props) {
        databases = Collections.synchronizedList(new ArrayList<>(size));
        this.name = name;
        for (int i = 0; i < size; i++) {
            addDatabase(new SynchronizedDatabase(Database.create(config)), props);
        }
    }

    /**
     * Adds a connection to the pool, connecting it first when needed.
     *
     * @param database the connection
     * @param props driver properties, or {@code null}
     */
    public void addDatabase(SynchronizedDatabase database, Properties props) {
        synchronized (databases) {
            if (!database.isConnected()) {
                if (name != null) {
                    database.setApplicationName(name + " - " + databases.size());
                }
                database.connect(props);
            }
            databases.add(database);
        }

    }

    /**
     * Returns the next connection in round-robin order.
     *
     * @return a pooled connection, or {@code null} when the pool is empty
     */
    public SynchronizedDatabase getNextDatabase() {
        synchronized (databases) {
            if (databases.isEmpty()) {
                return null;
            }
            return databases.get((int) (gets++ % databases.size()));
        }
    }

    /**
     * Returns the pooled connections.
     *
     * @return the synchronized list backing the pool
     */
    public List<SynchronizedDatabase> getDatabases() {
        return databases;
    }

    /**
     * Returns the pool name.
     *
     * @return the name
     */
    public String getName() {
        return name;
    }

    /**
     * Sets the pool name.
     *
     * @param name the name
     */
    public void setName(String name) {
        this.name = name;
    }

}
