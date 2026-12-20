package github.alexozk.database;

import com.google.gson.JsonObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Connection lifecycle and failure handling on a real database: every kind of failed statement must leave the
 * connection usable, committed work must be visible to other connections, failed callbacks must not leave locks
 * behind, the non-throwing API must return its documented sentinels, connections must recover after a disconnect
 * or a server-side kill, read-only mode must reject writes, SQL files must run, and pools must stay consistent
 * under concurrent transactions.
 *
 * <p>Run with no argument for SQLite (file database), with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class ConnectionRobustnessTest {

    private final TestKit t;
    private final boolean postgres;
    /** PostgreSQL or MySQL: every connection is a new session on the same server. */
    private final boolean server;
    private final String target;
    private final String[] args;
    private File sqliteFile;

    private ConnectionRobustnessTest(TestKit t, String[] args) {
        this.t = t;
        this.args = args;
        this.postgres = TestKit.isPostgres(args);
        this.target = TestKit.target(args);
        this.server = !"sqlite".equals(target);
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ConnectionRobustnessTest " + TestKit.target(args));
        ConnectionRobustnessTest test = new ConnectionRobustnessTest(t, args);
        Database db = test.open();
        try {
            db.tryExecuteVoid("DROP TABLE IF EXISTS cr_items");
            db.tryExecuteVoid("CREATE TABLE cr_items (id INTEGER PRIMARY KEY, name VARCHAR(40) NOT NULL UNIQUE)");
            test.recoversFromFailures(db);
            test.sentinels(db);
            test.noLockLeakAfterCallbackFailure(db);
            test.sqlFiles(db);
            test.readOnly(db);
            db = test.reconnects(db);
            if (test.postgres) {
                test.databaseLifecycle(db);
                test.dynamicPoolWhenConnectionsAreRefused();
            }
            test.concurrentTransfers();
        } finally {
            Database last = db;
            TestKit.quietly(() -> last.tryExecuteVoid("DROP TABLE IF EXISTS cr_items"));
            TestKit.quietly(() -> last.tryExecuteVoid("DROP TABLE IF EXISTS cr_accounts"));
            TestKit.quietly(last::tryDisconnect);
        }
        t.done();
    }

    private String l(String text) {
        return target + " " + text;
    }

    /** SQLite uses one file so that several connections see the same data. */
    private Database open() throws Exception {
        if (server) {
            return TestKit.open(args);
        }
        if (sqliteFile == null) {
            sqliteFile = TestKit.tempFile("robust", ".db");
        }
        return TestKit.file(sqliteFile);
    }

    private long countFromOtherConnection(String sql) throws Exception {
        Database other = open();
        try {
            return other.tryExecuteAsJson(sql).get(0).getAsJsonObject().get("total").getAsLong();
        } finally {
            other.tryDisconnect();
        }
    }

    // ------------------------------------------------------------------ failures leave the connection usable

    private void recoversFromFailures(Database db) throws Exception {
        String[] labels = {"syntax error", "unknown table", "unknown column through the builder",
            "wrong number of parameters", "UNIQUE violation", "NOT NULL violation", "exception thrown by a callback",
            "failed metadata read", "invalid table name given to getColumns", "failed tryExecuteAsJson"};
        List<TestKit.ThrowingRunnable> failures = new ArrayList<>();
        failures.add(() -> db.tryExecuteUpdate("INSERT INTO cr_items VALUES (oops"));
        failures.add(() -> db.tryExecuteUpdate("INSERT INTO cr_missing (id) VALUES (?)", 1));
        failures.add(() -> db.query().table("cr_items").where("no_such_column", 1).tryCount());
        failures.add(() -> db.tryExecuteUpdate("INSERT INTO cr_items (id, name) VALUES (?, ?)", 1));
        failures.add(() -> db.tryExecuteUpdate("INSERT INTO cr_items (id, name) VALUES (?, ?)", 900, "dup-0"));
        failures.add(() -> db.tryExecuteUpdate("INSERT INTO cr_items (id, name) VALUES (?, ?)", 901, null));
        failures.add(() -> db.tryExecute(rs -> {
            rs.next();
            throw new IllegalStateException("bug in user code");
        }, "SELECT * FROM cr_items"));
        // drivers answer metadata calls with their own queries; a failing one must not leave the transaction aborted
        failures.add(() -> db.readMetadata(meta -> {
            try (java.sql.Statement statement = meta.getConnection().createStatement()) {
                statement.executeQuery("SELECT * FROM cr_missing_meta");
            }
            return null;
        }));
        failures.add(() -> db.getColumns("cr_\u0000items"));
        failures.add(() -> db.tryExecuteAsJson("SELECT * FROM cr_missing"));
        db.tryExecuteUpdate("INSERT INTO cr_items (id, name) VALUES (?, ?)", 1000, "dup-0");
        for (int i = 0; i < failures.size(); i++) {
            t.rejects(Exception.class, failures.get(i), l("a " + labels[i] + " throws"));
            int id = i + 1;
            t.succeeds(() -> db.tryExecuteUpdate("INSERT INTO cr_items (id, name) VALUES (?, ?)", id, "after-" + id),
                    l("the next statement after a " + labels[i] + " succeeds"));
            t.equal(countFromOtherConnection("SELECT COUNT(*) AS total FROM cr_items WHERE id = " + id), 1L,
                    l("the statement after a " + labels[i] + " is committed (visible to another connection)"));
        }
        t.equal(countFromOtherConnection("SELECT COUNT(*) AS total FROM cr_items WHERE id >= 900 AND id < 1000"), 0L,
                l("failed inserts left no rows"));
        if (postgres) {
            long pid = db.tryExecuteAsJson("SELECT pg_backend_pid() AS pid").get(0).getAsJsonObject().get("pid")
                    .getAsLong();
            TestKit.quietly(() -> db.tryExecuteUpdate("INSERT INTO cr_missing (id) VALUES (?)", 1));
            Database other = open();
            try {
                String state = other.tryExecuteAsJson("SELECT state FROM pg_stat_activity WHERE pid = " + pid).get(0)
                        .getAsJsonObject().get("state").getAsString();
                t.equal(state, "idle", l("after a failed statement the session is idle, not left inside an open"
                        + " transaction"));
            } finally {
                other.tryDisconnect();
            }
        }
    }

    // ------------------------------------------------------------------ non-throwing API

    private void sentinels(Database db) throws Exception {
        t.equal(db.executeUpdate("UPDATE cr_missing SET x = 1"), -1, l("executeUpdate returns -1 on error"));
        t.equal(db.executeVoid("DROP TABLE cr_missing"), false, l("executeVoid returns false on error"));
        t.equal(db.executeAsJson("SELECT * FROM cr_missing"), null, l("executeAsJson returns null on error"));
        t.equal(db.executeAsJsonObject("SELECT * FROM cr_missing"), null, l("executeAsJsonObject returns null on error"));
        t.equal(db.query().table("cr_missing").count(), -1L, l("Query.count returns -1 on error"));
        t.equal(db.query().table("cr_missing").getAsJsonArray(), null, l("Query.getAsJsonArray returns null on error"));
        t.equal(db.query().table("cr_missing").where("id", 1).delete(), -1L, l("Query.delete returns -1 on error"));
        t.equal(db.query().table("cr_missing").set("x", 1).update(), -1L, l("Query.update returns -1 on error"));
        final boolean[] called = {false};
        db.executeTransaction(tx -> tx.tryExecuteUpdate("UPDATE cr_missing SET x = 1"), error -> called[0] = true);
        t.check(called[0], l("executeTransaction(block, callback) reports the error to the callback"));
        t.succeeds(() -> db.tryExecuteUpdate("UPDATE cr_items SET name = name WHERE id = 1"),
                l("connection is usable after the sentinel calls"));
    }

    // ------------------------------------------------------------------ locks

    private void noLockLeakAfterCallbackFailure(Database db) throws Exception {
        db.tryExecuteVoid("CREATE TABLE cr_locked (id INTEGER)");
        db.tryExecuteUpdate("INSERT INTO cr_locked (id) VALUES (?)", 1);
        try {
            db.tryExecute(rs -> {
                rs.next();
                throw new IllegalStateException("callback failure");
            }, "SELECT * FROM cr_locked");
        } catch (IllegalStateException expected) {
            // the callback failed on purpose
        }
        Database other = open();
        try {
            if (postgres) {
                other.tryExecuteVoid("SET lock_timeout = '2s'");
            } else if (server) {
                other.tryExecuteVoid("SET SESSION lock_wait_timeout = 5");
            }
            other.tryExecuteVoid("DROP TABLE cr_locked");
            t.check(true, l("a failed SELECT callback does not keep the table locked for other connections"));
        } catch (Exception error) {
            t.check(false, l("a failed SELECT callback does not keep the table locked for other connections | "
                    + TypeRoundTripTest.rootCause(error)));
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE cr_locked"));
        } finally {
            other.tryDisconnect();
        }
    }

    // ------------------------------------------------------------------ SQL files

    private void sqlFiles(Database db) throws Exception {
        File file = TestKit.tempFile("script", ".sql");
        String script = "-- comment with ; semicolon\n"
                + "CREATE TABLE cr_script (id INTEGER, note VARCHAR(80));\n"
                + "INSERT INTO cr_script (id, note) VALUES (1, 'semi;colon');\n"
                + "/* block ; comment */ INSERT INTO cr_script (id, note) VALUES (2, 'São Paulo ção');\n"
                + "INSERT INTO cr_script (id, note) VALUES (3, 'it''s');\n";
        Files.write(file.toPath(), script.getBytes(StandardCharsets.UTF_8));
        try {
            db.tryExecuteFile(file);
            t.equal(db.query().table("cr_script").tryCount(), 3L, l("executeFile runs every statement of the script"));
            t.equal(db.query().table("cr_script").where("id", 2).getAsJsonArray().get(0).getAsJsonObject()
                    .get("note").getAsString(), "São Paulo ção", l("executeFile reads the script as UTF-8"));
        } catch (Exception error) {
            t.check(false, l("executeFile runs a script with comments and ';' inside strings | "
                    + TypeRoundTripTest.rootCause(error)));
        } finally {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS cr_script"));
        }
    }

    // ------------------------------------------------------------------ read-only

    private void readOnly(Database db) throws Exception {
        Database ro;
        if (server) {
            ro = TestKit.open(args);
            ro.trySetReadOnly(true);
        } else {
            ro = new SQLite(sqliteFile);
            ro.tryConnect(true);
        }
        try {
            t.equal(ro.query().table("cr_items").where("id", 1).tryCount(), 1L, l("read-only connection can read"));
            t.rejects(Exception.class, () -> ro.tryExecuteUpdate("INSERT INTO cr_items (id, name) VALUES (?, ?)",
                    50, "ro"), l("read-only connection rejects writes"));
            t.equal(countFromOtherConnection("SELECT COUNT(*) AS total FROM cr_items WHERE id = 50"), 0L,
                    l("rejected read-only write left no row"));
        } finally {
            ro.tryDisconnect();
        }
    }

    // ------------------------------------------------------------------ reconnect

    private Database reconnects(Database db) throws Exception {
        db.tryDisconnect();
        t.check(!db.isConnected(), l("isConnected() is false after disconnect"));
        t.rejects(SQLException.class, () -> db.tryExecuteUpdate("UPDATE cr_items SET name = name WHERE id = 1"),
                l("a statement after disconnect() fails: a connection closed on purpose is not reopened automatically"));
        t.check(!db.isConnected(), l("isConnected() is still false: nothing reconnected"));
        db.tryConnect();
        db.getConnection().close(); // lost without disconnect(): the automatic reconnection applies
        t.succeeds(() -> db.tryExecuteUpdate("UPDATE cr_items SET name = name WHERE id = 1"),
                l("a statement after the connection was lost reconnects automatically (autoreconnect = true)"));
        t.check(db.isConnected(), l("isConnected() is true after the automatic reconnect"));
        if (!postgres) {
            return db;
        }
        Database killer = TestKit.open(args);
        try {
            long pid = db.tryExecuteAsJson("SELECT pg_backend_pid() AS pid").get(0).getAsJsonObject().get("pid")
                    .getAsLong();
            killer.tryExecuteAsJson("SELECT pg_terminate_backend(" + pid + ") AS done");
            Thread.sleep(200);
            t.succeeds(() -> db.tryExecuteUpdate("UPDATE cr_items SET name = name WHERE id = 1"),
                    l("a statement after the server killed the session reconnects automatically"));
            long newPid = db.tryExecuteAsJson("SELECT pg_backend_pid() AS pid").get(0).getAsJsonObject()
                    .get("pid").getAsLong();
            t.check(newPid != pid, l("the session was replaced by a new backend"));
        } catch (Exception error) {
            t.check(false, l("reconnect after server-side kill | " + TypeRoundTripTest.rootCause(error)));
        } finally {
            killer.tryDisconnect();
        }
        return db;
    }

    // ------------------------------------------------------------------ PostgreSQL database lifecycle

    private void databaseLifecycle(Database db) throws Exception {
        String name = "robust_tmp_" + Long.toHexString(System.nanoTime());
        try {
            t.check(db.tryCreateDatabase(name), l("tryCreateDatabase creates " + name));
            t.check(java.util.Arrays.asList(db.getDatabases()).contains(name), l("getDatabases lists the new database"));
            t.check(db.tryDropDatabase(name), l("tryDropDatabase drops it"));
            t.check(!java.util.Arrays.asList(db.getDatabases()).contains(name), l("dropped database is gone"));
        } catch (Exception error) {
            t.check(false, l("create/drop database | " + TypeRoundTripTest.rootCause(error)));
        } finally {
            forceDropDatabase(db, name);
        }
        String auto = "robust_auto_" + Long.toHexString(System.nanoTime());
        PostgreSQL fresh = new PostgreSQL(System.getProperty("tests.pg.host", "localhost"),
                Integer.getInteger("tests.pg.port", 5432), System.getProperty("tests.pg.user", "postgres"),
                System.getProperty("tests.pg.password", "postgres"), auto);
        try {
            t.check(fresh.connectOrCreateDatabase(), l("connectOrCreateDatabase creates a missing database"));
            t.check(fresh.isConnected(), l("connectOrCreateDatabase leaves the connection open"));
        } finally {
            TestKit.quietly(fresh::tryDisconnect);
            forceDropDatabase(db, auto);
        }
    }

    /** Cleanup that does not depend on the library: DROP DATABASE needs auto-commit in PostgreSQL. */
    private static void forceDropDatabase(Database db, String name) {
        TestKit.quietly(() -> {
            java.sql.Connection connection = db.getConnection();
            boolean auto = connection.getAutoCommit();
            connection.setAutoCommit(true);
            try (java.sql.Statement statement = connection.createStatement()) {
                statement.execute("DROP DATABASE IF EXISTS \"" + name + "\"");
            } finally {
                connection.setAutoCommit(auto);
            }
        });
    }

    // ------------------------------------------------------------------ dynamic pool when the server refuses

    private void dynamicPoolWhenConnectionsAreRefused() throws Exception {
        Database admin = TestKit.open(args);
        try {
            TestKit.quietly(() -> admin.tryExecuteVoid("DROP ROLE IF EXISTS cr_limited"));
            admin.tryExecuteVoid("CREATE ROLE cr_limited LOGIN PASSWORD 'limited' CONNECTION LIMIT 1");
            JsonObject config = new JsonObject();
            config.addProperty("jdbc", PostgreSQL.JDBC);
            config.addProperty("host", System.getProperty("tests.pg.host", "localhost"));
            config.addProperty("port", Integer.getInteger("tests.pg.port", 5432));
            config.addProperty("user", "cr_limited");
            config.addProperty("password", "limited");
            config.addProperty("database", System.getProperty("tests.pg.database", "chatgpt"));
            PoolDynamicDatabase pool = new PoolDynamicDatabase("cr-limited", 1, 3, config);
            SynchronizedDatabase first = pool.allocateNextDatabase();
            t.check(first != null, l("dynamic pool allocates the first connection"));
            SynchronizedDatabase second;
            try {
                second = pool.allocateNextDatabase();
                t.check(true, l("dynamic pool survives a refused connection while growing (shares or returns null)"));
            } catch (Exception error) {
                second = null;
                t.check(false, l("dynamic pool survives a refused connection while growing | " + error));
            }
            try {
                SynchronizedDatabase third = pool.allocateNextDatabase();
                t.check(third != null, l("dynamic pool keeps working after a refused connection"));
            } catch (Exception error) {
                t.check(false, l("dynamic pool keeps working after a refused connection | " + error));
            }
            TestKit.quietly(() -> pool.releaseDatabase(first));
            if (second != null) {
                SynchronizedDatabase s = second;
                TestKit.quietly(() -> pool.releaseDatabase(s));
            }
            TestKit.quietly(first::tryDisconnect);
        } finally {
            TestKit.quietly(() -> admin.tryExecuteVoid("SELECT pg_terminate_backend(pid) FROM pg_stat_activity"
                    + " WHERE usename = 'cr_limited'"));
            TestKit.quietly(() -> admin.tryExecuteVoid("DROP ROLE IF EXISTS cr_limited"));
            admin.tryDisconnect();
        }
    }

    // ------------------------------------------------------------------ concurrent transfers

    private void concurrentTransfers() throws Exception {
        Database setup = open();
        int accounts = 6;
        int start = 1000;
        try {
            setup.tryExecuteVoid("DROP TABLE IF EXISTS cr_accounts");
            setup.tryExecuteVoid("CREATE TABLE cr_accounts (id INTEGER PRIMARY KEY, balance INTEGER NOT NULL)");
            for (int i = 1; i <= accounts; i++) {
                setup.tryExecuteUpdate("INSERT INTO cr_accounts (id, balance) VALUES (?, ?)", i, start);
            }
        } finally {
            setup.tryDisconnect();
        }
        List<SynchronizedDatabase> connections = new ArrayList<>();
        int threads = 8;
        int poolSize = server ? 4 : 1;
        for (int i = 0; i < poolSize; i++) {
            SynchronizedDatabase shared = new SynchronizedDatabase(open());
            if (!server) {
                shared.tryExecuteVoid("PRAGMA busy_timeout = 5000");
            }
            connections.add(shared);
        }
        AtomicInteger committed = new AtomicInteger();
        AtomicInteger aborted = new AtomicInteger();
        List<String> unexpected = Collections.synchronizedList(new ArrayList<>());
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        for (int w = 0; w < threads; w++) {
            int worker = w;
            executor.submit(() -> {
                java.util.Random random = new java.util.Random(worker);
                SynchronizedDatabase db = connections.get(worker % connections.size());
                for (int i = 0; i < 60; i++) {
                    int from = 1 + random.nextInt(accounts);
                    int to = 1 + random.nextInt(accounts);
                    int amount = 1 + random.nextInt(50);
                    boolean fail = random.nextInt(5) == 0;
                    try {
                        db.executeTransaction(tx -> {
                            tx.tryExecuteUpdate("UPDATE cr_accounts SET balance = balance - ? WHERE id = ?", amount, from);
                            tx.tryExecuteUpdate("UPDATE cr_accounts SET balance = balance + ? WHERE id = ?", amount, to);
                            if (fail) {
                                throw new IllegalStateException("abort transfer");
                            }
                        });
                        committed.incrementAndGet();
                    } catch (IllegalStateException expected) {
                        aborted.incrementAndGet();
                    } catch (Exception error) {
                        String text = String.valueOf(error.getMessage());
                        if (text.contains("deadlock") || text.contains("could not serialize")
                                || text.contains("SQLITE_BUSY") || text.contains("locked")) {
                            aborted.incrementAndGet();
                        } else {
                            unexpected.add(error.toString());
                        }
                    }
                }
            });
        }
        executor.shutdown();
        boolean finished = executor.awaitTermination(120, TimeUnit.SECONDS);
        t.check(finished, l("concurrent transfers finish"));
        t.check(unexpected.isEmpty(), l("concurrent transfers raise no unexpected errors"
                + (unexpected.isEmpty() ? "" : " | " + unexpected.size() + " e.g. " + unexpected.get(0))));
        Database check = open();
        try {
            long total = check.tryExecuteAsJson("SELECT SUM(balance) AS total FROM cr_accounts").get(0)
                    .getAsJsonObject().get("total").getAsLong();
            t.equal(total, (long) accounts * start, l("total balance is preserved after " + committed.get()
                    + " committed and " + aborted.get() + " rolled back concurrent transfers"));
        } finally {
            check.tryDisconnect();
            for (SynchronizedDatabase shared : connections) {
                TestKit.quietly(shared::tryDisconnect);
            }
        }
    }
}
