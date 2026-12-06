package github.alexozk.database;

import com.google.gson.JsonObject;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * {@link Database#CONNECTIONS}: a database is listed while its connection is open, once, and leaves the list when it
 * is disconnected or a connection attempt fails; a {@link SynchronizedDatabase} is listed in place of the database it
 * wraps, also across automatic reconnections; a pool lists each of its connections; many threads opening and closing
 * connections at the same time leave the list consistent.
 *
 * <p>Other suites of the same run may leave connections open, so every check looks only at the databases it created.
 * Arguments: none for SQLite, {@code postgres} or {@code mysql} as in {@link TestKit#open(String[])}.</p>
 */
public final class ConnectionListTest {

    private final TestKit t;
    private final String[] args;
    private final String target;
    private final File file;

    private ConnectionListTest(TestKit t, String[] args, File file) {
        this.t = t;
        this.args = args;
        this.target = TestKit.target(args);
        this.file = file;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("ConnectionListTest " + target);
        File file = "sqlite".equals(target) ? TestKit.tempFile("connections", ".db") : null;
        ConnectionListTest test = new ConnectionListTest(t, args, file);
        test.openAndClose();
        test.failures();
        test.wrapper();
        test.pool();
        if (!"sqlite".equals(target)) {
            test.lostConnection();
        }
        test.threads();
        t.done();
    }

    // ------------------------------------------------------------------ helpers

    /** A new, connected database. */
    private Database open() throws Exception {
        return file != null ? TestKit.file(file) : TestKit.open(args);
    }

    /** How many times the database is in the list (by identity). */
    private static int listed(Database database) {
        int count = 0;
        synchronized (Database.CONNECTIONS) {
            for (Database listed : Database.CONNECTIONS) {
                if (listed == database) {
                    count++;
                }
            }
        }
        return count;
    }

    private void check(String text, Callable<String> body) {
        String problem;
        try {
            problem = body.call();
        } catch (Throwable error) {
            problem = "threw " + error;
        }
        t.check(problem == null, target + " " + text + (problem == null ? "" : " | " + problem));
    }

    private JsonObject config() {
        JsonObject config = new JsonObject();
        if (file != null) {
            config.addProperty("jdbc", SQLite.JDBC);
            config.addProperty("database", file.getAbsolutePath());
            return config;
        }
        boolean postgres = "postgres".equals(target);
        String prefix = postgres ? "tests.pg." : "tests.mysql.";
        config.addProperty("jdbc", postgres ? PostgreSQL.JDBC : MySQL.JDBC);
        config.addProperty("host", System.getProperty(prefix + "host", "localhost"));
        config.addProperty("port", Integer.getInteger(prefix + "port", postgres ? 5432 : 3306));
        config.addProperty("user", System.getProperty(prefix + "user", postgres ? "postgres" : "root"));
        config.addProperty("password", System.getProperty(prefix + "password", postgres ? "postgres" : ""));
        config.addProperty("database", System.getProperty(prefix + "database", postgres ? "chatgpt" : "test"));
        return config;
    }

    // ------------------------------------------------------------------ checks

    private void openAndClose() {
        check("a connected database is listed once and leaves the list when disconnected", () -> {
            Database db = open();
            int whileOpen = listed(db);
            db.tryDisconnect();
            int afterClose = listed(db);
            return whileOpen == 1 && afterClose == 0 ? null : "listed " + whileOpen + " time(s) open, " + afterClose + " closed";
        });
        check("connecting again and reconnecting keep the database listed once", () -> {
            Database db = open();
            db.tryConnect();
            db.tryConnect();
            db.connect();
            int count = listed(db);
            db.tryDisconnect();
            return count == 1 ? null : "listed " + count + " times";
        });
        check("disconnecting twice, or a database never connected, does not fail", () -> {
            Database db = open();
            db.tryDisconnect();
            db.tryDisconnect();
            Database never = file != null ? new SQLite(file) : Database.create(config());
            never.disconnect();
            return listed(db) == 0 && listed(never) == 0 ? null : "still listed";
        });
    }

    private void failures() {
        check("a connection that fails to open is not listed", () -> {
            Database broken;
            if (file != null) {
                broken = new SQLite(new File(new File(file.getParentFile(), "no-such-folder-" + System.nanoTime()), "x.db"));
            } else {
                JsonObject config = config();
                config.addProperty("port", 1);
                broken = Database.create(config);
                broken.setConnectTimeout(2);
            }
            boolean opened = broken.connect();
            return !opened && listed(broken) == 0 ? null : "opened " + opened + ", listed " + listed(broken);
        });
    }

    private void wrapper() {
        check("wrapping a connected database lists the wrapper in its place", () -> {
            Database inner = open();
            SynchronizedDatabase shared = new SynchronizedDatabase(inner);
            int wrapperCount = listed(shared);
            int innerCount = listed(inner);
            shared.tryDisconnect();
            return wrapperCount == 1 && innerCount == 0 && listed(shared) == 0 && listed(inner) == 0 ? null
                    : "wrapper " + wrapperCount + ", inner " + innerCount + " while open; after closing wrapper "
                    + listed(shared) + ", inner " + listed(inner);
        });
        check("a wrapper connected through itself is listed, not the database inside", () -> {
            Database inner = file != null ? new SQLite(file) : Database.create(config());
            SynchronizedDatabase shared = new SynchronizedDatabase(inner);
            shared.tryConnect();
            int wrapperCount = listed(shared);
            int innerCount = listed(inner);
            shared.tryDisconnect();
            return wrapperCount == 1 && innerCount == 0 ? null : "wrapper " + wrapperCount + ", inner " + innerCount;
        });
    }

    private void pool() {
        check("a pool lists each of its connections, and none after they are closed", () -> {
            PoolDatabase pool = new PoolDatabase("connections", 3, config());
            List<SynchronizedDatabase> connections = new ArrayList<>(pool.getDatabases());
            int open = 0;
            for (SynchronizedDatabase connection : connections) {
                open += listed(connection);
            }
            for (SynchronizedDatabase connection : connections) {
                connection.tryDisconnect();
            }
            int closed = 0;
            for (SynchronizedDatabase connection : connections) {
                closed += listed(connection);
            }
            return open == 3 && closed == 0 ? null : open + " listed open, " + closed + " after closing";
        });
    }

    private void lostConnection() {
        check("after the server closes the connection, the automatic reconnection keeps the wrapper listed once", () -> {
            SynchronizedDatabase shared = new SynchronizedDatabase(open());
            Database killer = open();
            try {
                boolean postgres = "postgres".equals(target);
                long pid = shared.tryExecuteAsJson(postgres ? "SELECT pg_backend_pid() AS p" : "SELECT CONNECTION_ID() AS p")
                        .get(0).getAsJsonObject().get("p").getAsLong();
                if (postgres) {
                    killer.tryExecuteAsJsonObject("SELECT pg_terminate_backend(?)", (int) pid);
                } else {
                    killer.tryExecuteVoid("KILL " + pid);
                }
                Thread.sleep(300);
                shared.tryExecuteAsJson("SELECT 1 AS one");
                int count = listed(shared);
                return count == 1 ? null : "wrapper listed " + count + " times";
            } finally {
                TestKit.quietly(shared::tryDisconnect);
                TestKit.quietly(killer::tryDisconnect);
            }
        });
    }

    private void threads() {
        check("16 threads opening and closing connections 25 times each leave none of them listed", () -> {
            ExecutorService pool = Executors.newFixedThreadPool(16);
            List<Future<String>> results = new ArrayList<>();
            List<Database> all = java.util.Collections.synchronizedList(new ArrayList<>());
            try {
                for (int thread = 0; thread < 16; thread++) {
                    results.add(pool.submit(() -> {
                        for (int i = 0; i < 25; i++) {
                            Database db = open();
                            all.add(db);
                            if (listed(db) != 1) {
                                return "a new connection was listed " + listed(db) + " times";
                            }
                            db.tryDisconnect();
                        }
                        return null;
                    }));
                }
                for (Future<String> result : results) {
                    String problem = result.get(180, TimeUnit.SECONDS);
                    if (problem != null) {
                        return problem;
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            int left = 0;
            for (Database db : all) {
                left += listed(db);
            }
            return left == 0 ? null : left + " closed connections still listed";
        });
    }
}
