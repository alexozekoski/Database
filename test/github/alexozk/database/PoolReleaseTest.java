package github.alexozk.database;

import com.google.gson.JsonObject;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A connection closed with {@link Database#disconnect()} is never reopened automatically, only by
 * {@link Database#connect()}; a {@link PoolDynamicDatabase} disconnects the connections it removes, so a connection
 * used after it was given back (a model that kept it, a borrower that gave it back twice) fails with SQL state
 * {@code 08003} instead of opening a connection outside the pool that nobody would close. A connection lost without
 * {@code disconnect()} still reconnects automatically, and a connection whose setup fails right after opening is
 * closed.
 *
 * <p>On PostgreSQL every check also counts the server sessions with the pool's {@code application_name}. Other suites
 * of the same run may leave connections open, so every check looks only at the connections it created. Arguments:
 * none for SQLite, {@code postgres} or {@code mysql} as in {@link TestKit#open(String[])}.</p>
 */
public final class PoolReleaseTest {

    private static final AtomicInteger NAMES = new AtomicInteger();

    private final TestKit t;
    private final String[] args;
    private final String target;
    private final File file;
    private Database admin;

    private PoolReleaseTest(TestKit t, String[] args, File file) {
        this.t = t;
        this.args = args;
        this.target = TestKit.target(args);
        this.file = file;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("PoolReleaseTest " + target);
        File file = "sqlite".equals(target) ? TestKit.tempFile("poolrelease", ".db") : null;
        PoolReleaseTest test = new PoolReleaseTest(t, args, file);
        test.admin = file != null ? TestKit.file(file) : TestKit.open(args);
        try {
            test.disconnectOnPurpose();
            test.usedAfterRelease();
            test.releasedTwice();
            test.lostConnection();
            test.setupFails();
            test.threads();
        } finally {
            TestKit.quietly(test.admin::tryDisconnect);
        }
        t.done();
    }

    // ------------------------------------------------------------------ helpers

    private boolean postgres() {
        return "postgres".equals(target);
    }

    /** A pool name nobody else uses, so the server sessions of one check can be counted apart. */
    private static String name(String what) {
        return "prt" + NAMES.incrementAndGet() + what;
    }

    private JsonObject config() {
        JsonObject config = new JsonObject();
        if (file != null) {
            config.addProperty("jdbc", SQLite.JDBC);
            config.addProperty("database", file.getAbsolutePath());
            return config;
        }
        String prefix = postgres() ? "tests.pg." : "tests.mysql.";
        config.addProperty("jdbc", postgres() ? PostgreSQL.JDBC : MySQL.JDBC);
        config.addProperty("host", System.getProperty(prefix + "host", "localhost"));
        config.addProperty("port", Integer.getInteger(prefix + "port", postgres() ? 5432 : 3306));
        config.addProperty("user", System.getProperty(prefix + "user", postgres() ? "postgres" : "root"));
        config.addProperty("password", System.getProperty(prefix + "password", postgres() ? "postgres" : ""));
        config.addProperty("database", System.getProperty(prefix + "database", postgres() ? "chatgpt" : "test"));
        return config;
    }

    /**
     * Server sessions whose {@code application_name} is the pool's name followed by {@code -n} (PostgreSQL), or
     * {@code expected} elsewhere, where the server cannot tell the sessions apart.
     */
    private int sessions(String pool, int expected) throws Exception {
        if (!postgres()) {
            return expected;
        }
        Thread.sleep(150); // a closed session takes a moment to leave pg_stat_activity
        // the name comes from name(): letters and digits only, safe to write into the SQL
        return admin.tryExecuteAsJson("SELECT COUNT(*) AS c FROM pg_stat_activity WHERE application_name LIKE '"
                + pool + "-%'").get(0).getAsJsonObject().get("c").getAsInt();
    }

    /** Ends the server sessions a check left behind, so a failed check does not affect the next ones. */
    private void endSessions(String pool) {
        if (postgres()) {
            TestKit.quietly(() -> admin.tryExecuteAsJsonObject("SELECT COUNT(pg_terminate_backend(pid)) AS c"
                    + " FROM pg_stat_activity WHERE application_name LIKE ?", pool + "-%"));
        }
    }

    /** How many times the database is in {@link Database#CONNECTIONS} (by identity). */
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

    /** {@code null} when the statement failed with SQL state 08003, a description of what happened otherwise. */
    private static String refused(Callable<?> statement) {
        try {
            Object result = statement.call();
            return "the statement ran and returned " + result;
        } catch (SQLException error) {
            return "08003".equals(error.getSQLState()) ? null
                    : "failed with SQL state " + error.getSQLState() + ": " + error.getMessage();
        } catch (Throwable error) {
            return "failed with " + error;
        }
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

    // ------------------------------------------------------------------ checks

    private void disconnectOnPurpose() {
        check("a statement after disconnect() fails with SQL state 08003 and does not reconnect", () -> {
            Database db = Database.create(config());
            db.tryConnect();
            db.tryExecuteAsJson("SELECT 1 AS one");
            db.disconnect();
            String problem = refused(() -> db.tryExecuteAsJson("SELECT 1 AS one"));
            if (problem == null && db.isConnected()) {
                problem = "the connection was opened again";
            }
            return problem;
        });
        check("every kind of statement after disconnect() fails without reconnecting", () -> {
            Database db = Database.create(config());
            db.tryConnect();
            db.disconnect();
            StringBuilder problems = new StringBuilder();
            String[] names = {"tryExecuteAsJson", "tryExecuteAsJsonObject", "tryExecuteUpdate", "tryExecuteVoid",
                "tryExecute", "executeTransaction"};
            Callable<?>[] statements = {
                () -> db.tryExecuteAsJson("SELECT 1 AS one"),
                () -> db.tryExecuteAsJsonObject("SELECT ? AS one", 1),
                () -> db.tryExecuteUpdate("SELECT 1"),
                () -> db.tryExecuteVoid("SELECT 1"),
                () -> {
                    db.tryExecute(resultSet -> { }, "SELECT 1");
                    return "ran";
                },
                () -> {
                    try {
                        db.executeTransaction(tx -> tx.tryExecuteVoid("SELECT 1"));
                    } catch (SQLException error) {
                        throw error;
                    } catch (Exception error) {
                        throw error.getCause() instanceof SQLException ? (SQLException) error.getCause()
                                : new SQLException(error);
                    }
                    return "ran";
                }
            };
            for (int i = 0; i < statements.length; i++) {
                String problem = refused(statements[i]);
                if (problem != null) {
                    problems.append(names[i]).append(": ").append(problem).append("; ");
                }
            }
            if (db.isConnected()) {
                problems.append("the connection was opened again");
            }
            return problems.length() == 0 ? null : problems.toString();
        });
        check("the methods that do not throw return their failure value after disconnect() and do not reconnect", () -> {
            Database db = Database.create(config());
            db.tryConnect();
            db.disconnect();
            boolean failed = db.executeAsJson("SELECT 1 AS one") == null && db.executeUpdate("SELECT 1") == -1
                    && !db.executeVoid("SELECT 1");
            return failed && !db.isConnected() ? null : "failed " + failed + ", connected " + db.isConnected();
        });
        check("tryReconnect() does not reopen a connection closed with disconnect()", () -> {
            Database db = Database.create(config());
            db.tryConnect();
            db.disconnect();
            boolean reopened = db.tryReconnect();
            return !reopened && !db.isConnected() && listed(db) == 0 ? null
                    : "tryReconnect returned " + reopened + ", connected " + db.isConnected();
        });
        check("isDisconnectedOnPurpose() is true after disconnect() and false again after connect()", () -> {
            Database db = Database.create(config());
            boolean before = db.isDisconnectedOnPurpose();
            db.tryConnect();
            boolean open = db.isDisconnectedOnPurpose();
            db.disconnect();
            boolean closed = db.isDisconnectedOnPurpose();
            db.tryConnect();
            boolean again = db.isDisconnectedOnPurpose();
            db.disconnect();
            return !before && !open && closed && !again ? null
                    : "never connected " + before + ", open " + open + ", closed " + closed + ", connected again " + again;
        });
        check("connect() by hand reopens it, and a connection lost afterwards reconnects automatically again", () -> {
            Database db = Database.create(config());
            db.tryConnect();
            db.disconnect();
            if (!db.connect()) {
                return "connect() failed";
            }
            db.tryExecuteAsJson("SELECT 1 AS one");
            db.getConnection().close(); // lost, not disconnected: the driver's connection is gone
            db.tryExecuteAsJson("SELECT 1 AS one");
            boolean connected = db.isConnected();
            db.disconnect();
            return connected ? null : "the lost connection was not reopened";
        });
        check("a SynchronizedDatabase follows the same rules as the database it wraps", () -> {
            SynchronizedDatabase shared = new SynchronizedDatabase(Database.create(config()));
            shared.tryConnect();
            shared.disconnect();
            String problem = refused(() -> shared.tryExecuteAsJson("SELECT 1 AS one"));
            if (problem != null) {
                return problem;
            }
            if (shared.tryReconnect() || shared.isConnected() || !shared.isDisconnectedOnPurpose()) {
                return "the wrapper reopened the connection or does not report disconnect()";
            }
            shared.tryConnect();
            shared.getConnection().close();
            boolean reopened = shared.tryReconnect();
            boolean connected = shared.isConnected();
            shared.disconnect();
            return reopened && connected ? null : "the wrapper's tryReconnect() did not reopen a lost connection";
        });
    }

    private void usedAfterRelease() {
        check("a connection used after the pool removed it fails, and no session outside the pool is left open", () -> {
            String pool = name("used");
            PoolDynamicDatabase dynamic = new PoolDynamicDatabase(pool, 1, 4, config());
            SynchronizedDatabase keep = dynamic.allocateNextDatabase();
            try {
                StringBuilder problems = new StringBuilder();
                for (int i = 0; i < 5; i++) {
                    SynchronizedDatabase db = dynamic.allocateNextDatabase(); // above min: removed on release
                    db.tryExecuteAsJson("SELECT 1 AS one");
                    int left = dynamic.releaseDatabase(db);
                    String problem = left != 0 ? "release returned " + left
                            : refused(() -> db.tryExecuteAsJson("SELECT 2 AS two")); // e.g. a model that kept it
                    if (problem == null && (db.isConnected() || listed(db) != 0)) {
                        problem = "the released connection is open again";
                    }
                    if (problem != null) {
                        problems.append("round ").append(i).append(": ").append(problem).append("; ");
                    }
                }
                int open = sessions(pool, 1);
                if (open != 1) {
                    problems.append(open).append(" server sessions, the pool holds 1");
                }
                return problems.length() == 0 ? null : problems.toString();
            } finally {
                keep.disconnect();
                endSessions(pool);
            }
        });
        check("a connection the pool kept (at min) still works after it was given back", () -> {
            String pool = name("min");
            PoolDynamicDatabase dynamic = new PoolDynamicDatabase(pool, 1, 2, config());
            SynchronizedDatabase only = dynamic.allocateNextDatabase();
            try {
                int left = dynamic.releaseDatabase(only);
                only.tryExecuteAsJson("SELECT 1 AS one");
                SynchronizedDatabase next = dynamic.allocateNextDatabase();
                return left == 0 && only.isConnected() && next == only && sessions(pool, 1) == 1 ? null
                        : "release returned " + left + ", connected " + only.isConnected() + ", same " + (next == only);
            } finally {
                only.disconnect();
                endSessions(pool);
            }
        });
    }

    private void releasedTwice() {
        check("giving a connection back twice while another borrower uses it: that borrower gets the error, nothing"
                + " extra opens", () -> {
            String pool = name("twice");
            PoolDynamicDatabase dynamic = new PoolDynamicDatabase(pool, 1, 2, config());
            SynchronizedDatabase first = dynamic.allocateNextDatabase(); // connection 1
            try {
                SynchronizedDatabase second = dynamic.allocateNextDatabase(); // connection 2
                SynchronizedDatabase third = dynamic.allocateNextDatabase(); // max reached: shares connection 1
                SynchronizedDatabase fourth = dynamic.allocateNextDatabase(); // shares connection 2
                if (first == second || third != first || fourth != second) {
                    return "the pool did not share the connections as expected (test assumption)";
                }
                dynamic.releaseDatabase(second);
                dynamic.releaseDatabase(second); // bug in a borrower: given back twice, so connection 2 is removed
                String problem = refused(() -> fourth.tryExecuteAsJson("SELECT 1 AS one")); // the other borrower
                if (problem == null && fourth.isConnected()) {
                    problem = "the connection was opened again";
                }
                int open = sessions(pool, 1);
                return problem != null ? problem : open == 1 ? null : open + " server sessions, the pool holds 1";
            } finally {
                first.disconnect();
                endSessions(pool);
            }
        });
        check("giving back a connection that is no longer in the pool returns -1 and changes nothing", () -> {
            String pool = name("gone");
            PoolDynamicDatabase dynamic = new PoolDynamicDatabase(pool, 1, 3, config());
            SynchronizedDatabase keep = dynamic.allocateNextDatabase();
            SynchronizedDatabase next = null;
            try {
                SynchronizedDatabase extra = dynamic.allocateNextDatabase();
                int first = dynamic.releaseDatabase(extra);
                int again = dynamic.releaseDatabase(extra);
                next = dynamic.allocateNextDatabase(); // a new connection, never the removed one
                return first == 0 && again == -1 && next != extra && next.isConnected() && !extra.isConnected() ? null
                        : "first " + first + ", again " + again + ", removed one handed out again " + (next == extra);
            } finally {
                keep.disconnect();
                if (next != null) {
                    next.disconnect();
                }
                endSessions(pool);
            }
        });
    }

    private void lostConnection() {
        check("a connection lost without disconnect() still reconnects automatically", () -> {
            Database db = Database.create(config());
            db.tryConnect();
            db.getConnection().close();
            db.tryExecuteAsJson("SELECT 1 AS one");
            boolean connected = db.isConnected() && !db.isDisconnectedOnPurpose();
            db.disconnect();
            return connected ? null : "not reconnected";
        });
        if (file != null) {
            return;
        }
        check("a pooled connection the server closed reconnects automatically and stays the pool's", () -> {
            String pool = name("kill");
            PoolDynamicDatabase dynamic = new PoolDynamicDatabase(pool, 1, 2, config());
            SynchronizedDatabase db = dynamic.allocateNextDatabase();
            try {
                long pid = db.tryExecuteAsJson(postgres() ? "SELECT pg_backend_pid() AS p" : "SELECT CONNECTION_ID() AS p")
                        .get(0).getAsJsonObject().get("p").getAsLong();
                if (postgres()) {
                    admin.tryExecuteAsJsonObject("SELECT pg_terminate_backend(?) AS done", (int) pid);
                } else {
                    admin.tryExecuteVoid("KILL " + pid);
                }
                Thread.sleep(300);
                db.tryExecuteAsJson("SELECT 1 AS one");
                dynamic.releaseDatabase(db);
                SynchronizedDatabase next = dynamic.allocateNextDatabase();
                int open = sessions(pool, 1);
                return db.isConnected() && next == db && open == 1 ? null
                        : "connected " + db.isConnected() + ", same " + (next == db) + ", " + open + " sessions";
            } finally {
                db.disconnect();
                endSessions(pool);
            }
        });
    }

    /** A connection whose {@code setAutoCommit} fails, recording the real connection in {@code opened}. */
    private static Connection breakSetup(Connection real, AtomicReference<Connection> opened) {
        opened.set(real);
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, arguments) -> {
                    if ("setAutoCommit".equals(method.getName())) {
                        throw new SQLException("setup refused by the test");
                    }
                    try {
                        return method.invoke(real, arguments);
                    } catch (InvocationTargetException error) {
                        throw error.getCause();
                    }
                });
    }

    private Database failingSetup(AtomicReference<Connection> opened) {
        JsonObject config = config();
        if (file != null) {
            return new SQLite(config) {
                @Override
                protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
                    return breakSetup(super.tryConnectWithProps(url, props), opened);
                }
            };
        }
        if (postgres()) {
            return new PostgreSQL(config) {
                @Override
                protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
                    return breakSetup(super.tryConnectWithProps(url, props), opened);
                }
            };
        }
        return new MySQL(config) {
            @Override
            protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
                return breakSetup(super.tryConnectWithProps(url, props), opened);
            }
        };
    }

    private void setupFails() {
        check("a connection whose setup fails right after opening is closed, not left open", () -> {
            String pool = name("setup");
            AtomicReference<Connection> opened = new AtomicReference<>();
            Database db = failingSetup(opened);
            db.setApplicationName(pool + "-1");
            boolean threw = false;
            try {
                db.tryConnect();
            } catch (SQLException expected) {
                threw = true;
            }
            try {
                Connection real = opened.get();
                int open = sessions(pool, 0);
                return threw && real != null && real.isClosed() && !db.isConnected() && listed(db) == 0 && open == 0
                        ? null : "threw " + threw + ", closed " + (real != null && real.isClosed()) + ", connected "
                        + db.isConnected() + ", " + open + " server sessions";
            } finally {
                endSessions(pool);
            }
        });
    }

    private void threads() {
        check("16 threads borrowing and giving back correctly leave only min connections open", () -> {
            String pool = name("ok");
            PoolDynamicDatabase dynamic = new PoolDynamicDatabase(pool, 1, 6, config());
            Set<SynchronizedDatabase> seen = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
            AtomicReference<String> problem = new AtomicReference<>();
            run(16, () -> {
                for (int i = 0; i < 60; i++) {
                    SynchronizedDatabase db = dynamic.allocateNextDatabase();
                    seen.add(db);
                    try {
                        db.tryExecuteAsJson("SELECT 1 AS one");
                    } catch (Exception error) {
                        problem.compareAndSet(null, "a borrower failed: " + error);
                    } finally {
                        dynamic.releaseDatabase(db);
                    }
                }
            });
            try {
                int connected = connected(seen);
                int open = sessions(pool, connected);
                return problem.get() != null ? problem.get() : connected == 1 && open == 1 ? null
                        : connected + " connections still open (min 1), " + open + " server sessions, "
                        + seen.size() + " used";
            } finally {
                disconnectAll(seen);
                endSessions(pool);
            }
        });
        check("16 threads that keep using connections after giving them back never open one outside the pool", () -> {
            String pool = name("bad");
            PoolDynamicDatabase dynamic = new PoolDynamicDatabase(pool, 1, 6, config());
            Set<SynchronizedDatabase> seen = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
            AtomicInteger refused = new AtomicInteger();
            AtomicReference<String> problem = new AtomicReference<>();
            run(16, () -> {
                for (int i = 0; i < 60; i++) {
                    SynchronizedDatabase db = dynamic.allocateNextDatabase();
                    seen.add(db);
                    try {
                        db.tryExecuteAsJson("SELECT 1 AS one");
                    } catch (Exception error) {
                        problem.compareAndSet(null, "a borrower failed while holding the connection: " + error);
                    }
                    dynamic.releaseDatabase(db);
                    try {
                        db.tryExecuteAsJson("SELECT 2 AS two"); // after giving it back
                    } catch (SQLException error) {
                        if ("08003".equals(error.getSQLState())) {
                            refused.incrementAndGet();
                        } else {
                            problem.compareAndSet(null, "unexpected error after release: " + error);
                        }
                    }
                }
            });
            try {
                int connected = connected(seen);
                int open = sessions(pool, connected);
                return problem.get() != null ? problem.get() : connected == 1 && open == 1 ? null
                        : connected + " connections open (min 1), " + open + " server sessions, " + seen.size()
                        + " used, " + refused.get() + " statements refused";
            } finally {
                disconnectAll(seen);
                endSessions(pool);
            }
        });
    }

    private static int connected(Set<SynchronizedDatabase> seen) {
        int connected = 0;
        synchronized (seen) {
            for (SynchronizedDatabase db : seen) {
                if (db.isConnected()) {
                    connected++;
                }
            }
        }
        return connected;
    }

    private static void disconnectAll(Set<SynchronizedDatabase> seen) {
        synchronized (seen) {
            for (SynchronizedDatabase db : seen) {
                db.disconnect();
            }
        }
    }

    private static void run(int threads, Runnable body) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            Future<?>[] futures = new Future<?>[threads];
            for (int i = 0; i < threads; i++) {
                futures[i] = pool.submit(body);
            }
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.MINUTES);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
