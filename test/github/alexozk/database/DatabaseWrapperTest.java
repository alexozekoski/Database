package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * {@link SynchronizedDatabase} must behave exactly like the database it wraps: every setting it exposes reaches the
 * wrapped database, every operation returns what the wrapped database returns, and concurrent callers do not lose
 * rows. Also covers the connection settings of {@link Database} (JSON configuration, timeouts, listener, debugger)
 * and the non-throwing methods when the connection cannot be opened.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class DatabaseWrapperTest {

    @Table("dw_items")
    public static class Item extends ModelSerial<Item> {

        @Column("name") public String name;
        @Column("qty") public Integer qty;
    }

    private final TestKit t;
    private final Database inner;
    private final SynchronizedDatabase sync;
    private final String target;
    private final boolean postgres;

    private DatabaseWrapperTest(TestKit t, Database inner, String target) {
        this.t = t;
        this.inner = inner;
        this.sync = new SynchronizedDatabase(inner);
        this.target = target;
        this.postgres = target.equals("postgres");
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("DatabaseWrapperTest " + target);
        Database db = TestKit.open(args);
        DatabaseWrapperTest test = new DatabaseWrapperTest(t, db, target);
        try {
            test.cleanup();
            test.identity();
            test.settings();
            test.operations();
            test.files();
            test.concurrency();
            test.configuration();
            test.listenerAndDebugger();
            test.unreachable();
        } finally {
            test.cleanup();
            db.tryDisconnect();
        }
        t.done();
    }

    private void cleanup() {
        TestKit.quietly(() -> inner.tryExecuteVoid("DROP TABLE IF EXISTS dw_items"));
        TestKit.quietly(() -> inner.tryExecuteVoid("DROP TABLE IF EXISTS dw_schema"));
        TestKit.quietly(() -> inner.tryExecuteVoid("DROP TABLE IF EXISTS dw_file"));
    }

    private String l(String text) {
        return target + " " + text;
    }

    // ------------------------------------------------------------------ identity

    private void identity() throws Exception {
        t.equal(sync.getName(), inner.getName(), l("getName is the wrapped name"));
        t.equal(sync.getHost(), inner.getHost(), l("getHost"));
        t.equal(sync.getPort(), inner.getPort(), l("getPort"));
        t.equal(sync.getUser(), inner.getUser(), l("getUser"));
        t.equal(sync.getPassword(), inner.getPassword(), l("getPassword"));
        t.equal(sync.getDatabase(), inner.getDatabase(), l("getDatabase"));
        t.equal(sync.getJdbc(), inner.getJdbc(), l("getJdbc"));
        t.check(sync.getDialect() == inner.getDialect(), l("getDialect is the wrapped dialect"));
        t.check(sync.getConnection() == inner.getConnection(), l("getConnection is the wrapped connection"));
        t.check(sync.isConnected() && inner.isConnected(), l("isConnected"));
        t.equal(sync.length(), inner.length(), l("length"));
        t.equal(sync.isReadOnly(), inner.isReadOnly(), l("isReadOnly"));
    }

    // ------------------------------------------------------------------ settings

    /** Every one-argument setter of the wrapper must change the wrapped database, as seen through both getters. */
    private void settings() throws Exception {
        List<String> checked = new ArrayList<>();
        for (Method setter : SynchronizedDatabase.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(setter.getModifiers()) || !setter.getName().startsWith("set")
                    || setter.getParameterCount() != 1) {
                continue;
            }
            String property = setter.getName().substring(3);
            Class<?> type = setter.getParameterTypes()[0];
            Method getter = getter(property, type);
            Object value = sample(type);
            if (getter == null || value == null) {
                continue;
            }
            Object original = getter.invoke(inner);
            setter.invoke(sync, value);
            boolean ok = value.equals(getter.invoke(inner)) && value.equals(getter.invoke(sync));
            t.check(ok, l("set" + property + " through the wrapper reaches the wrapped database"));
            setter.invoke(sync, original);
            checked.add(property);
        }
        t.check(checked.containsAll(Arrays.asList("ConnectTimeout", "SocketTimeout", "LoginTimeout", "MaxReconnectAttempts",
                "Autoreconnect", "Debugger", "Props")), l("the expected settings were checked: " + checked));

        Throwable direct = attempt(() -> inner.trySetReadOnly(false));
        Throwable wrapped = attempt(() -> sync.trySetReadOnly(false));
        t.check((direct == null) == (wrapped == null), l("trySetReadOnly behaves the same through the wrapper"));
        if (postgres) {
            sync.trySetReadOnly(true);
            t.check(inner.isReadOnly(), l("trySetReadOnly(true) through the wrapper"));
            sync.setReadOnly(false);
            t.check(!inner.isReadOnly(), l("setReadOnly(false) through the wrapper"));
        }
    }

    private static Method getter(String property, Class<?> type) {
        for (String prefix : new String[]{"get", "is"}) {
            try {
                Method method = Database.class.getMethod(prefix + property);
                if (method.getReturnType() == type) {
                    return method;
                }
            } catch (NoSuchMethodException ignored) {
                // try the next prefix
            }
        }
        return null;
    }

    private static Object sample(Class<?> type) {
        if (type == int.class) {
            return 7;
        }
        if (type == boolean.class) {
            return Boolean.TRUE;
        }
        if (type == Properties.class) {
            Properties props = new Properties();
            props.setProperty("wrapper", "yes");
            return props;
        }
        if (type == String.class) {
            return "wrapper-test";
        }
        return null;
    }

    private static Throwable attempt(TestKit.ThrowingRunnable action) {
        try {
            action.run();
            return null;
        } catch (Throwable error) {
            return error;
        }
    }

    // ------------------------------------------------------------------ operations

    private void operations() throws Exception {
        sync.createTableIfNotExist(Item.class);
        t.check(inner.hasTable("dw_items"), l("createTableIfNotExist through the wrapper creates the table"));
        t.check(Arrays.asList(sync.getTables()).contains("dw_items"), l("getTables through the wrapper"));
        t.equal(sync.getTablesAsJson().size(), inner.getTablesAsJson().size(), l("getTablesAsJson matches"));
        t.equal(sync.getColumns("dw_items").length, inner.getColumns("dw_items").length, l("getColumns matches"));
        t.equal(sync.getColumnsAsJson("dw_items"), inner.getColumnsAsJson("dw_items"), l("getColumnsAsJson matches"));
        t.equal(sync.foreingKeys("dw_items"), inner.foreingKeys("dw_items"), l("foreingKeys matches"));
        t.equal(sync.getDatabasesAsJson(), inner.getDatabasesAsJson(), l("getDatabasesAsJson matches"));

        sync.tryExecuteUpdate("INSERT INTO dw_items (name, qty) VALUES (?, ?)", "a", 1);
        t.equal(sync.getNextSequecialId("dw_items", "id"), inner.getNextSequecialId("dw_items", "id"),
                l("getNextSequecialId matches"));
        t.equal(sync.executeAsJsonObject("SELECT name FROM dw_items"), inner.executeAsJsonObject("SELECT name FROM dw_items"),
                l("executeAsJsonObject matches"));
        t.equal(sync.tryExecuteAsJson("SELECT name, qty FROM dw_items"), inner.tryExecuteAsJson("SELECT name, qty FROM dw_items"),
                l("tryExecuteAsJson matches"));
        t.equal(sync.queryToSqlString("SELECT ?", null, 5), inner.queryToSqlString("SELECT ?", null, 5),
                l("queryToSqlString matches"));

        sync.tryExecuteSchemaChange(Arrays.asList("CREATE TABLE dw_schema (id INTEGER)",
                "INSERT INTO dw_schema (id) VALUES (1)"));
        t.equal(inner.tryExecuteAsJson("SELECT id FROM dw_schema").size(), 1, l("tryExecuteSchemaChange through the wrapper"));
        t.rejects(Exception.class, () -> sync.tryExecuteSchemaChange(Arrays.asList("INSERT INTO dw_schema (id) VALUES (2)",
                "INSERT INTO dw_missing (id) VALUES (3)")), l("a failing schema change throws through the wrapper"));
        t.equal(inner.tryExecuteAsJson("SELECT id FROM dw_schema").size(), 1, l("a failing schema change is rolled back"));

        t.check(sync.query(Item.class).tryCount() == 1L && sync.query().table("dw_items").tryCount() == 1L,
                l("queries built on the wrapper run on the wrapped database"));
        Item item = new Item();
        item.setDatabase(sync);
        item.name = "b";
        item.qty = 2;
        item.tryInsert();
        t.check(item.getId() != null && inner.query(Item.class).where("id", item.getId()).tryCount() == 1L,
                l("a model bound to the wrapper is saved in the wrapped database"));

        if (!postgres) {
            SQLite scratch = TestKit.memory();
            SynchronizedDatabase scratchSync = new SynchronizedDatabase(scratch);
            scratch.tryExecuteVoid("CREATE TABLE a (x INTEGER)");
            scratch.tryExecuteVoid("CREATE TABLE b (x INTEGER)");
            scratchSync.dropAllTables();
            t.equal(scratch.getTables().length, 0, l("dropAllTables through the wrapper"));
            scratch.tryDisconnect();
        }
    }

    private void files() throws Exception {
        File script = TestKit.tempFile("dw", ".sql");
        Files.write(script.toPath(), ("CREATE TABLE dw_file (n INTEGER);\nINSERT INTO dw_file (n) VALUES (1);\n"
                + "INSERT INTO dw_file (n) VALUES (2);\n").getBytes(StandardCharsets.UTF_8));
        t.check(sync.tryExecuteFile(script), l("tryExecuteFile(File) through the wrapper"));
        t.equal(inner.tryExecuteAsJson("SELECT n FROM dw_file").size(), 2, l("every statement of the file ran"));
        inner.tryExecuteVoid("DROP TABLE dw_file");
        t.check(sync.tryExecuteFile(script.getAbsolutePath()), l("tryExecuteFile(String) through the wrapper"));
        t.equal(inner.tryExecuteAsJson("SELECT n FROM dw_file").size(), 2, l("tryExecuteFile(String) ran the file"));
        t.check(!sync.executeFile(new File(script.getParentFile(), "dw-missing-" + System.nanoTime() + ".sql")),
                l("executeFile returns false for a missing file"));
    }

    // ------------------------------------------------------------------ concurrency

    private void concurrency() throws Exception {
        inner.tryExecuteVoid("DELETE FROM dw_items");
        int threads = 8;
        int each = 40;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int worker = i;
            futures.add(pool.submit(() -> {
                for (int j = 0; j < each; j++) {
                    if (j % 2 == 0) {
                        sync.tryExecuteUpdate("INSERT INTO dw_items (name, qty) VALUES (?, ?)", "w" + worker, j);
                    } else {
                        Item item = new Item();
                        item.setDatabase(sync);
                        item.name = "m" + worker;
                        item.qty = j;
                        item.tryInsert();
                    }
                    sync.tryExecuteAsJson("SELECT count(*) AS n FROM dw_items");
                }
                return null;
            }));
        }
        boolean ok = true;
        for (Future<?> future : futures) {
            try {
                future.get(60, TimeUnit.SECONDS);
            } catch (Exception error) {
                ok = false;
                System.out.println("worker failed: " + error);
            }
        }
        pool.shutdownNow();
        t.check(ok, l("concurrent inserts and reads through the wrapper do not fail"));
        t.equal(inner.query().table("dw_items").tryCount(), (long) threads * each, l("no row is lost under concurrency"));
        t.equal(inner.query().table("dw_items").countDistinct("id"), (long) threads * each, l("every id is unique"));
    }

    // ------------------------------------------------------------------ configuration

    private void configuration() {
        SQLite db = new SQLite(":memory:");
        JsonObject json = JsonParser.parseString("{\"jdbc\":\"" + SQLite.JDBC + "\",\"host\":\"h\",\"port\":15,\"user\":\"u\","
                + "\"password\":\"p\",\"database\":\":memory:\",\"connect_timeout\":3,\"login_timeout\":4,"
                + "\"socket_timeout\":5,\"application_name\":\"app\",\"debugger\":true}").getAsJsonObject();
        db.setJsonConfig(json);
        t.check("h".equals(db.getHost()) && Integer.valueOf(15).equals(db.getPort()) && "u".equals(db.getUser())
                && "p".equals(db.getPassword()) && ":memory:".equals(db.getDatabase()), l("setJsonConfig sets the connection"));
        t.check(db.getConnectTimeout() == 3 && db.getLoginTimeout() == 4 && db.getSocketTimeout() == 5
                && "app".equals(db.getApplicationName()) && db.isDebugger(), l("setJsonConfig sets timeouts, name and debugger"));
        db.setJsonConfig(JsonParser.parseString("{\"jdbc\":\"" + SQLite.JDBC + "\",\"host\":null,\"database\":\":memory:\"}")
                .getAsJsonObject());
        t.check(db.getHost() == null && db.getPort() == null, l("setJsonConfig accepts null and missing values"));
        t.rejects(Exception.class, () -> db.setJsonConfig(new JsonObject()), l("setJsonConfig requires jdbc"));

        Properties props = new Properties();
        props.setProperty("x", "1");
        db.setProps(props);
        db.setMaxReconnectAttempts(9);
        db.setAutoreconnect(false);
        t.check(db.getProps() == props && db.getMaxReconnectAttempts() == 9 && !db.isAutoreconnect(),
                l("setProps, setMaxReconnectAttempts, setAutoreconnect"));
    }

    // ------------------------------------------------------------------ listener and debugger

    private void listenerAndDebugger() throws Exception {
        List<String> seen = new ArrayList<>();
        DatabaseListener previous = Database.DEFAULT_LISTENER;
        Database.DEFAULT_LISTENER = (query, database) -> seen.add(query);
        PrintStream out = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            inner.tryExecuteAsJsonObject("SELECT name FROM dw_items WHERE qty = ?", 12345);
            t.check(seen.stream().anyMatch(q -> q.contains("SELECT name FROM dw_items") && q.contains("12345")),
                    l("DEFAULT_LISTENER receives the SQL and its parameters"));
            System.setOut(new PrintStream(captured, true, "UTF-8"));
            inner.setDebugger(true);
            inner.tryExecuteAsJson("SELECT 'debug-marker' AS m");
            inner.setDebugger(false);
            inner.tryExecuteAsJson("SELECT 'silent-marker' AS m");
        } finally {
            System.setOut(out);
            inner.setDebugger(false);
            Database.DEFAULT_LISTENER = previous;
        }
        String printed = captured.toString("UTF-8");
        t.check(printed.contains("debug-marker"), l("setDebugger(true) prints the SQL"));
        t.check(!printed.contains("silent-marker"), l("setDebugger(false) stops printing"));
    }

    // ------------------------------------------------------------------ unreachable server

    private void unreachable() throws Exception {
        PostgreSQL down = new PostgreSQL("localhost", 1, "postgres", "postgres", "none");
        down.setConnectTimeout(2);
        down.setLoginTimeout(2);
        t.check(!down.connect(), l("connect() returns false when the server is unreachable"));
        t.check(!down.connect(false), l("connect(readOnly) returns false"));
        t.check(!down.connect(new Properties()), l("connect(props) returns false"));
        t.check(!down.connectOrCreateDatabase(), l("connectOrCreateDatabase() returns false"));
        t.check(!down.isConnected(), l("isConnected() is false"));
        t.succeeds(down::disconnect, l("disconnect() on a database that never connected does not throw"));
        t.rejects(Exception.class, down::tryConnect, l("tryConnect() throws when the server is unreachable"));

        SQLite closed = TestKit.memory();
        closed.tryDisconnect();
        t.check(!closed.isConnected(), l("isConnected() is false after tryDisconnect()"));
        closed.setAutoreconnect(false);
        t.equal(closed.executeUpdate("CREATE TABLE x (a INTEGER)"), -1,
                l("executeUpdate returns -1 when disconnected and auto-reconnect is off"));
        t.check(closed.executeAsJson("SELECT 1") == null, l("executeAsJson returns null when disconnected"));
        t.check(!closed.executeVoid("SELECT 1"), l("executeVoid returns false when disconnected"));
        t.check(!closed.isConnected(), l("with auto-reconnect off the database stays disconnected"));
        closed.setAutoreconnect(true);
        t.check(closed.executeAsJson("SELECT 1 AS one") == null && !closed.isConnected(),
                l("with auto-reconnect on, a connection closed with tryDisconnect() is still not reopened"));
        closed.tryConnect();
        closed.getConnection().close(); // lost, not disconnected
        t.check(closed.executeAsJson("SELECT 1 AS one") != null && closed.isConnected(),
                l("with auto-reconnect on (the default) the next query reopens a lost connection"));
        closed.tryDisconnect();
        t.succeeds(closed::disconnect, l("disconnect() twice does not throw"));
        JsonArray rows = inner.tryExecuteAsJson("SELECT 1 AS one");
        t.equal(rows.get(0).getAsJsonObject().get("one").getAsInt(), 1, l("the shared connection still works"));
    }
}
