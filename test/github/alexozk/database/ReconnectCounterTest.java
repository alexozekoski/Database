package github.alexozk.database;

import com.google.gson.JsonObject;
import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The automatic reconnection counters: {@link Database#getAutoReconnectCount()} (reconnections that opened the
 * connection) and {@link Database#getAutoReconnectAttempts()} (reconnections tried, opened or failed). They count
 * only what statements and transactions do on their own, not {@link Database#tryReconnect()} called by hand; an
 * explicit {@link Database#connect()} and {@link Database#resetAutoReconnectCounters()} set them back to zero.
 *
 * <p>A lost connection is simulated by closing the driver's connection (and, on PostgreSQL and MySQL, by ending the
 * session on the server); a failing reconnection by a driver subclass that refuses to connect while a flag is set.
 * Arguments: none for SQLite, {@code postgres} or {@code mysql} as in {@link TestKit#open(String[])}.</p>
 */
public final class ReconnectCounterTest {

    private final TestKit t;
    private final String target;
    private final File file;
    private Database admin;

    private ReconnectCounterTest(TestKit t, String[] args, File file) {
        this.t = t;
        this.target = TestKit.target(args);
        this.file = file;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("ReconnectCounterTest " + target);
        File file = "sqlite".equals(target) ? TestKit.tempFile("reconnectcounter", ".db") : null;
        ReconnectCounterTest test = new ReconnectCounterTest(t, args, file);
        test.admin = file != null ? TestKit.file(file) : TestKit.open(args);
        try {
            test.counting();
            test.zeroing();
            test.notCounted();
            test.failures();
            test.transactions();
            test.wrappers();
            test.server();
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

    private Database connected() throws SQLException {
        Database db = Database.create(config());
        db.tryConnect();
        return db;
    }

    /** Loses the connection without {@code disconnect()}: the driver's connection is closed under the database. */
    private static void lose(Database db) throws SQLException {
        db.getConnection().close();
    }

    private static String counts(Database db) {
        return "count " + db.getAutoReconnectCount() + ", attempts " + db.getAutoReconnectAttempts();
    }

    private static boolean is(Database db, long count, long attempts) {
        return db.getAutoReconnectCount() == count && db.getAutoReconnectAttempts() == attempts;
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

    /** A database of the target's driver that refuses to open a connection while {@code refuse} is set. */
    private Database refusing(AtomicBoolean refuse) {
        JsonObject config = config();
        if (file != null) {
            return new SQLite(config) {
                @Override
                protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
                    return refuse(refuse, () -> super.tryConnectWithProps(url, props));
                }
            };
        }
        if (postgres()) {
            return new PostgreSQL(config) {
                @Override
                protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
                    return refuse(refuse, () -> super.tryConnectWithProps(url, props));
                }
            };
        }
        return new MySQL(config) {
            @Override
            protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
                return refuse(refuse, () -> super.tryConnectWithProps(url, props));
            }
        };
    }

    /** Opens a connection through {@code open}, or fails like an unreachable server while {@code refuse} is set. */
    private interface Opener {
        Connection open() throws SQLException;
    }

    private static Connection refuse(AtomicBoolean refuse, Opener open) throws SQLException {
        if (refuse.get()) {
            throw new SQLException("server unreachable (simulated by the test)", "08001");
        }
        return open.open();
    }

    // ------------------------------------------------------------------ checks

    private void counting() {
        check("a new database and a fresh connection start with both counters at zero", () -> {
            Database db = Database.create(config());
            boolean before = is(db, 0, 0);
            db.tryConnect();
            boolean after = is(db, 0, 0);
            db.disconnect();
            return before && after ? null : "before connect " + before + ", after connect " + after;
        });
        check("a statement that finds the connection lost reconnects and counts 1 reconnection in 1 attempt", () -> {
            Database db = connected();
            lose(db);
            db.tryExecuteAsJson("SELECT 1 AS one");
            boolean ok = db.isConnected() && is(db, 1, 1);
            String now = counts(db);
            db.disconnect();
            return ok ? null : now;
        });
        check("every kind of statement counts its automatic reconnection (7 losses: count 7, attempts 7)", () -> {
            Database db = connected();
            db.tryExecuteVoid("CREATE TABLE IF NOT EXISTS rc_items (id INT)");
            Callable<?>[] statements = {
                () -> db.tryExecuteAsJson("SELECT 1 AS one"),
                () -> {
                    db.tryExecute(resultSet -> { }, "SELECT ? AS one", 1);
                    return null;
                },
                () -> db.tryExecuteUpdate("UPDATE rc_items SET id = id"),
                () -> db.tryExecuteUpdate("UPDATE rc_items SET id = id WHERE id = ?", 1),
                () -> db.tryExecuteVoid("SELECT 1"),
                () -> db.tryExecuteVoid("SELECT ?", 1),
                () -> {
                    db.tryExecute(resultSet -> { }, "SELECT 1");
                    return null;
                }
            };
            for (Callable<?> statement : statements) {
                lose(db);
                statement.call();
            }
            boolean ok = is(db, statements.length, statements.length);
            String now = counts(db);
            db.tryExecuteVoid("DROP TABLE rc_items");
            db.disconnect();
            return ok ? null : now;
        });
        check("statements on a connection that was not lost count nothing", () -> {
            Database db = connected();
            for (int i = 0; i < 20; i++) {
                db.tryExecuteAsJson("SELECT 1 AS one");
            }
            boolean ok = is(db, 0, 0);
            db.disconnect();
            return ok ? null : counts(db);
        });
    }

    private void zeroing() {
        check("an explicit tryConnect() sets both counters back to zero", () -> {
            Database db = connected();
            for (int i = 0; i < 3; i++) {
                lose(db);
                db.tryExecuteAsJson("SELECT 1 AS one");
            }
            String before = counts(db);
            db.tryConnect();
            boolean ok = is(db, 0, 0) && before.equals("count 3, attempts 3");
            db.disconnect();
            return ok ? null : "before " + before + ", after " + counts(db);
        });
        check("connect() (the variant that does not throw) also sets them back to zero, even after disconnect()", () -> {
            Database db = connected();
            lose(db);
            db.tryExecuteAsJson("SELECT 1 AS one");
            db.disconnect();
            boolean kept = is(db, 1, 1); // disconnect() does not touch them: they stay readable
            boolean opened = db.connect();
            boolean ok = kept && opened && is(db, 0, 0);
            db.disconnect();
            return ok ? null : "kept after disconnect " + kept + ", connect " + opened + ", now " + counts(db);
        });
        check("resetAutoReconnectCounters() sets both back to zero and counting goes on from there", () -> {
            Database db = connected();
            lose(db);
            db.tryExecuteAsJson("SELECT 1 AS one");
            db.resetAutoReconnectCounters();
            boolean zero = is(db, 0, 0);
            lose(db);
            db.tryExecuteAsJson("SELECT 1 AS one");
            boolean ok = zero && is(db, 1, 1) && db.isConnected();
            db.disconnect();
            return ok ? null : "zero after reset " + zero + ", then " + counts(db);
        });
        check("an automatic reconnection does not set the counters back to zero (it is not an explicit connect)", () -> {
            Database db = connected();
            for (int i = 1; i <= 5; i++) {
                lose(db);
                db.tryExecuteAsJson("SELECT 1 AS one");
                if (!is(db, i, i)) {
                    String now = counts(db);
                    db.disconnect();
                    return "after loss " + i + ": " + now;
                }
            }
            db.disconnect();
            return null;
        });
    }

    private void notCounted() {
        check("tryReconnect() called by hand reopens the connection but counts nothing and zeroes nothing", () -> {
            Database db = connected();
            lose(db);
            db.tryExecuteAsJson("SELECT 1 AS one"); // 1 automatic
            lose(db);
            boolean reopened = db.tryReconnect(); // by hand
            boolean ok = reopened && db.isConnected() && is(db, 1, 1);
            db.disconnect();
            return ok ? null : "reopened " + reopened + ", " + counts(db);
        });
        check("after disconnect() a statement fails without an attempt (nothing is tried)", () -> {
            Database db = connected();
            db.disconnect();
            try {
                db.tryExecuteAsJson("SELECT 1 AS one");
                return "the statement ran";
            } catch (SQLException expected) {
                return is(db, 0, 0) ? null : counts(db);
            }
        });
        check("with automatic reconnection off a lost connection fails and nothing is counted", () -> {
            Database db = connected();
            db.setAutoreconnect(false);
            lose(db);
            try {
                db.tryExecuteAsJson("SELECT 1 AS one");
                return "the statement ran";
            } catch (SQLException expected) {
                return is(db, 0, 0) && !db.isConnected() ? null : counts(db);
            } finally {
                db.setAutoreconnect(true);
            }
        });
        check("a database that was never connected counts nothing when a statement fails", () -> {
            Database db = Database.create(config());
            try {
                db.tryExecuteAsJson("SELECT 1 AS one");
                return "the statement ran";
            } catch (Exception expected) {
                return is(db, 0, 0) ? null : counts(db);
            }
        });
    }

    private void failures() {
        check("a reconnection that fails counts the attempt but not a reconnection", () -> {
            AtomicBoolean refuse = new AtomicBoolean();
            Database db = refusing(refuse);
            db.tryConnect();
            lose(db);
            refuse.set(true);
            boolean failed = false;
            try {
                db.tryExecuteAsJson("SELECT 1 AS one");
            } catch (SQLException expected) {
                failed = true;
            }
            boolean ok = failed && !db.isConnected() && is(db, 0, 1);
            String now = counts(db);
            refuse.set(false);
            TestKit.quietly(db::tryDisconnect);
            return ok ? null : "failed " + failed + ", " + now;
        });
        check("3 failed statements then 1 that works: count 1, attempts 4 (attempts - count = failures)", () -> {
            AtomicBoolean refuse = new AtomicBoolean();
            Database db = refusing(refuse);
            db.tryConnect();
            lose(db);
            refuse.set(true);
            int failed = 0;
            for (int i = 0; i < 3; i++) {
                try {
                    db.tryExecuteAsJson("SELECT 1 AS one");
                } catch (SQLException expected) {
                    failed++;
                }
            }
            refuse.set(false);
            db.tryExecuteAsJson("SELECT 1 AS one");
            boolean ok = failed == 3 && db.isConnected() && is(db, 1, 4)
                    && db.getAutoReconnectAttempts() - db.getAutoReconnectCount() == 3;
            String now = counts(db);
            db.disconnect();
            return ok ? null : "failed " + failed + ", " + now;
        });
        check("the methods that do not throw count a failed attempt too", () -> {
            AtomicBoolean refuse = new AtomicBoolean();
            Database db = refusing(refuse);
            db.tryConnect();
            lose(db);
            refuse.set(true);
            boolean failed = db.executeAsJson("SELECT 1 AS one") == null && db.executeUpdate("SELECT 1") == -1;
            boolean ok = failed && is(db, 0, 2);
            String now = counts(db);
            refuse.set(false);
            TestKit.quietly(db::tryDisconnect);
            return ok ? null : "failed " + failed + ", " + now;
        });
        check("an explicit connect after failures sets the counters back to zero", () -> {
            AtomicBoolean refuse = new AtomicBoolean();
            Database db = refusing(refuse);
            db.tryConnect();
            lose(db);
            refuse.set(true);
            TestKit.quietly(() -> db.tryExecuteAsJson("SELECT 1 AS one"));
            refuse.set(false);
            String before = counts(db);
            db.tryConnect();
            boolean ok = before.equals("count 0, attempts 1") && is(db, 0, 0);
            db.disconnect();
            return ok ? null : "before " + before + ", after " + counts(db);
        });
    }

    private void transactions() {
        check("a transaction that starts on a lost connection reconnects first and counts it", () -> {
            Database db = connected();
            lose(db);
            db.executeTransaction(tx -> tx.tryExecuteVoid("SELECT 1"));
            boolean ok = is(db, 1, 1);
            db.disconnect();
            return ok ? null : counts(db);
        });
        check("a connection lost inside a transaction is not retried and counts nothing", () -> {
            Database db = connected();
            boolean failed = false;
            try {
                db.executeTransaction(tx -> {
                    lose(tx);
                    tx.tryExecuteVoid("SELECT 1");
                });
            } catch (Exception expected) {
                failed = true;
            }
            boolean ok = failed && is(db, 0, 0);
            String now = counts(db);
            db.tryExecuteAsJson("SELECT 1 AS one"); // outside the transaction it reconnects again
            boolean after = is(db, 1, 1);
            db.disconnect();
            return ok && after ? null : "failed " + failed + ", inside " + now + ", after " + counts(db);
        });
    }

    private void wrappers() {
        check("a SynchronizedDatabase reports, counts and resets the counters of the database it wraps", () -> {
            Database inner = Database.create(config());
            SynchronizedDatabase shared = new SynchronizedDatabase(inner);
            shared.tryConnect();
            lose(shared);
            shared.tryExecuteAsJson("SELECT 1 AS one");
            boolean counted = is(shared, 1, 1) && is(inner, 1, 1);
            shared.resetAutoReconnectCounters();
            boolean reset = is(inner, 0, 0);
            lose(shared);
            shared.tryExecuteAsJson("SELECT 1 AS one");
            shared.tryConnect(); // explicit, through the wrapper
            boolean zeroed = is(shared, 0, 0);
            shared.disconnect();
            return counted && reset && zeroed ? null
                    : "counted " + counted + ", reset " + reset + ", zeroed by connect " + zeroed;
        });
        check("a pooled connection counts its reconnections, readable through the pool's wrapper", () -> {
            PoolDynamicDatabase pool = new PoolDynamicDatabase("rcpool", 1, 2, config());
            SynchronizedDatabase db = pool.allocateNextDatabase();
            try {
                lose(db);
                db.tryExecuteAsJson("SELECT 1 AS one");
                pool.releaseDatabase(db); // kept (min 1): the counters stay
                SynchronizedDatabase again = pool.allocateNextDatabase();
                return again == db && is(again, 1, 1) ? null : "same " + (again == db) + ", " + counts(again);
            } finally {
                db.disconnect();
            }
        });
        check("Database.CONNECTIONS can sum the reconnections of every open connection", () -> {
            Database a = connected();
            Database b = connected();
            lose(a);
            a.tryExecuteAsJson("SELECT 1 AS one");
            lose(b);
            b.tryExecuteAsJson("SELECT 1 AS one");
            lose(b);
            b.tryExecuteAsJson("SELECT 1 AS one");
            long sum = 0;
            synchronized (Database.CONNECTIONS) {
                for (Database listed : Database.CONNECTIONS) {
                    if (listed == a || listed == b) {
                        sum += listed.getAutoReconnectCount();
                    }
                }
            }
            a.disconnect();
            b.disconnect();
            return sum == 3 ? null : "sum " + sum;
        });
    }

    private void server() {
        if (file != null) {
            return;
        }
        check("a session ended on the server reconnects on the next statement and counts it", () -> {
            Database db = connected();
            long pid = db.tryExecuteAsJson(postgres() ? "SELECT pg_backend_pid() AS p" : "SELECT CONNECTION_ID() AS p")
                    .get(0).getAsJsonObject().get("p").getAsLong();
            if (postgres()) {
                admin.tryExecuteAsJson("SELECT pg_terminate_backend(" + pid + ") AS done");
            } else {
                admin.tryExecuteVoid("KILL " + pid);
            }
            Thread.sleep(300);
            db.tryExecuteAsJson("SELECT 1 AS one");
            boolean ok = db.isConnected() && is(db, 1, 1);
            String now = counts(db);
            db.disconnect();
            return ok ? null : now;
        });
    }

    private void threads() {
        check("8 threads sharing a SynchronizedDatabase: every attempt opened it, and at most one per loss", () -> {
            SynchronizedDatabase shared = new SynchronizedDatabase(Database.create(config()));
            shared.tryConnect();
            AtomicInteger losses = new AtomicInteger();
            AtomicInteger failures = new AtomicInteger();
            ExecutorService pool = Executors.newFixedThreadPool(8);
            try {
                Future<?>[] futures = new Future<?>[8];
                for (int i = 0; i < futures.length; i++) {
                    futures[i] = pool.submit(() -> {
                        for (int round = 0; round < 40; round++) {
                            try {
                                synchronized (shared) {
                                    if (shared.isConnected()) {
                                        lose(shared);
                                        losses.incrementAndGet();
                                    }
                                }
                                shared.tryExecuteAsJson("SELECT 1 AS one");
                            } catch (SQLException error) {
                                failures.incrementAndGet();
                            }
                        }
                        return null;
                    });
                }
                for (Future<?> future : futures) {
                    future.get(5, TimeUnit.MINUTES);
                }
            } finally {
                pool.shutdownNow();
            }
            long count = shared.getAutoReconnectCount();
            long attempts = shared.getAutoReconnectAttempts();
            shared.disconnect();
            return failures.get() == 0 && count == attempts && count >= 1 && count <= losses.get() ? null
                    : "failures " + failures.get() + ", losses " + losses.get() + ", count " + count
                    + ", attempts " + attempts;
        });
    }
}
