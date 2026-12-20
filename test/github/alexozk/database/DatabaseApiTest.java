package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import github.alexozk.database.dialect.MySQLDialect;
import github.alexozk.database.dialect.PostgreSQLDialect;
import github.alexozk.database.dialect.SQLiteDialect;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.Arrays;

/** Raw Database API: factories, JSON results, metadata, files and reconnection (SQLite file). */
public final class DatabaseApiTest {

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("DatabaseApiTest");
        factories(t);
        File file = TestKit.tempFile("database-api", ".db");
        SQLite db = new SQLite(file);
        t.check(!db.isConnected(), "New instance starts disconnected");
        db.tryConnect();
        try {
            identity(t, db);
            rawSql(t, db);
            metadata(t, db);
            sqlFile(t, db);
            reconnect(t, db);
            foreignKeysByDefault(t, db);
            cleanup(t, db);
        } finally {
            TestKit.quietly(db::tryDisconnect);
        }
        t.check(db.disconnect() && !db.isConnected(), "disconnect closes the connection");
        t.check(db.tryDropDatabase() && !file.exists(), "SQLite tryDropDatabase deletes the database file");

        SQLite invalid = new SQLite(new File(file.getParentFile(), "missing-dir-" + System.nanoTime() + "/x.db").getPath());
        t.check(!invalid.connect(), "connect() returns false instead of throwing on an invalid path");
        t.check(!invalid.isConnected(), "Failed connection stays disconnected");
        t.rejects(SQLException.class, invalid::tryConnect, "tryConnect() throws SQLException on an invalid path");
        t.done();
    }

    private static void factories(TestKit t) {
        Database pg = Database.create(PostgreSQL.JDBC, "db.local", 5432, "user", "secret", "app");
        t.check(pg instanceof PostgreSQL, "create(jdbc...) returns PostgreSQL");
        t.equal(pg.getHost(), "db.local", "Factory keeps host");
        t.equal(pg.getPort(), 5432, "Factory keeps port");
        t.equal(pg.getUser(), "user", "Factory keeps user");
        t.equal(pg.getPassword(), "secret", "Factory keeps password");
        t.equal(pg.getDatabase(), "app", "Factory keeps database");
        t.check(pg.getDialect() instanceof PostgreSQLDialect, "PostgreSQL uses PostgreSQLDialect");
        t.check(Database.create(MySQL.JDBC, "h", 3306, "u", "p", "d") instanceof MySQL, "create(jdbc...) returns MySQL");
        t.check(Database.create(SQLite.JDBC, null, null, null, null, "x.db") instanceof SQLite, "create(jdbc...) returns SQLite");
        t.equal(Database.create("oracle", "h", 1, "u", "p", "d"), null, "Unknown JDBC name returns null");

        JsonObject config = new JsonObject();
        config.addProperty("jdbc", MySQL.JDBC);
        config.addProperty("host", "127.0.0.1");
        config.addProperty("port", 3306);
        config.addProperty("user", "root");
        config.addProperty("password", "pw");
        config.addProperty("database", "shop");
        config.addProperty("connect_timeout", 7);
        config.addProperty("login_timeout", 8);
        config.addProperty("socket_timeout", 9);
        config.addProperty("application_name", "tests");
        config.addProperty("debugger", true);
        Database mysql = Database.create(config);
        t.check(mysql instanceof MySQL, "create(json) returns MySQL");
        t.check(mysql.getDialect() instanceof MySQLDialect, "MySQL uses MySQLDialect");
        t.equal(mysql.getConnectTimeout(), 7, "create(json) reads connect_timeout");
        t.equal(mysql.getLoginTimeout(), 8, "create(json) reads login_timeout");
        t.equal(mysql.getSocketTimeout(), 9, "create(json) reads socket_timeout");
        t.equal(mysql.getApplicationName(), "tests", "create(json) reads application_name");
        t.check(mysql.isDebugger(), "create(json) reads debugger");
        t.equal(mysql.getDatabase(), "shop", "create(json) reads database");
        config.addProperty("jdbc", "oracle");
        t.equal(Database.create(config), null, "create(json) with unknown jdbc returns null");

        JsonObject sqlite = new JsonObject();
        sqlite.addProperty("jdbc", SQLite.JDBC);
        sqlite.addProperty("database", ":memory:");
        Database fromJson = Database.create(sqlite);
        t.check(fromJson instanceof SQLite && fromJson.getHost() == null && fromJson.getPort() == null,
                "create(json) accepts SQLite without host/port");
    }

    private static void identity(TestKit t, SQLite db) {
        t.check(db.isConnected(), "tryConnect opens the connection");
        t.equal(db.getName(), SQLite.NAME, "getName");
        t.equal(db.getJdbc(), SQLite.JDBC, "getJdbc");
        t.check(db.getDialect() instanceof SQLiteDialect, "SQLite uses SQLiteDialect");
        t.check(db.getConnection() != null && db.getConnection() == db.getJdbcConnection(), "getConnection exposes JDBC connection");
        db.setDebugger(true);
        t.check(db.isDebugger(), "setDebugger(true)");
        db.setDebugger(false);
    }

    private static void rawSql(TestKit t, SQLite db) throws Exception {
        db.tryExecuteVoid("CREATE TABLE people (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT, score REAL, nick TEXT)");
        t.check(db.hasTable("people"), "tryExecuteVoid runs DDL");
        t.equal(db.tryExecuteUpdate("INSERT INTO people (name, score, nick) VALUES (?, ?, ?)", "Ana", 9.5, null), 1,
                "Parameterized INSERT returns affected rows");
        t.equal(db.tryExecuteUpdate("INSERT INTO people (name, score, nick) VALUES (?, ?, ?)", "Bruno", 7, "B"), 1,
                "Second INSERT");
        t.equal(db.executeUpdate("INSERT INTO people (name, score) VALUES ('Carla', 8)"), 1,
                "Non-parameterized executeUpdate");

        JsonObject result = db.tryExecuteAsJsonObject("SELECT id, name, score, nick FROM people ORDER BY id");
        JsonArray head = result.getAsJsonArray("head");
        JsonArray body = result.getAsJsonArray("body");
        t.equal(head.toString(), "[\"id\",\"name\",\"score\",\"nick\"]", "JSON result head lists column labels");
        t.equal(body.size(), 3, "JSON result body lists rows");
        JsonObject ana = body.get(0).getAsJsonObject();
        t.equal(ana.get("name").getAsString(), "Ana", "String column becomes JSON string");
        t.check(ana.get("score").getAsJsonPrimitive().isNumber(), "Numeric column becomes JSON number");
        t.check(ana.get("nick").isJsonNull(), "NULL becomes JsonNull");

        JsonArray filtered = db.executeAsJson("SELECT name FROM people WHERE score >= ? ORDER BY name", 8);
        t.equal(filtered.size(), 2, "executeAsJson(query, params) binds values");
        t.equal(filtered.get(1).getAsJsonObject().get("name").getAsString(), "Carla", "Bound query keeps ORDER BY");
        JsonObject withParams = db.executeAsJsonObject("SELECT COUNT(*) AS total FROM people WHERE name <> ?", "Ana");
        t.equal(withParams.getAsJsonArray("body").get(0).getAsJsonObject().get("total").getAsInt(), 2,
                "executeAsJsonObject(query, params)");
        t.equal(db.tryExecuteAsJson("SELECT * FROM people").size(), 3, "tryExecuteAsJson without parameters");

        String[] names = new String[3];
        int[] index = {0};
        db.tryExecute(rs -> {
            while (rs.next()) {
                names[index[0]++] = rs.getString("name");
            }
        }, "SELECT name FROM people WHERE id > ? ORDER BY id", 0);
        t.equal(names, new String[]{"Ana", "Bruno", "Carla"}, "tryExecute(callback, query, params) streams the ResultSet");

        JsonObject keys = db.tryExecuteReturnigGeneratedKeysAsJson("INSERT INTO people (name) VALUES (?)", "Generated");
        t.check(keys.size() == 1 && keys.entrySet().iterator().next().getValue().getAsLong() == 4,
                "tryExecuteReturnigGeneratedKeysAsJson returns the generated key");

        t.equal(db.executeAsJson("SELECT * FROM missing_table"), null, "executeAsJson returns null on SQL error");
        t.rejects(SQLException.class, () -> db.tryExecuteAsJson("SELECT * FROM missing_table"),
                "tryExecuteAsJson throws SQLException instead of returning null");
        t.equal(db.executeUpdate("UPDATE missing_table SET x = 1"), -1, "executeUpdate returns -1 on SQL error");
        t.check(!db.executeVoid("DROP TABLE missing_table"), "executeVoid returns false on SQL error");
        t.rejects(SQLException.class, () -> db.tryExecuteUpdate("UPDATE missing_table SET x = ?", 1),
                "tryExecuteUpdate throws SQLException on SQL error");
        t.check(db.isConnected(), "Connection survives SQL errors");
        t.equal(db.tryExecuteAsJson("SELECT * FROM people").size(), 4, "Failed statements do not roll back committed rows");
    }

    private static void metadata(TestKit t, SQLite db) throws Exception {
        db.tryExecuteVoid("CREATE TABLE orders (id INTEGER PRIMARY KEY, person_id INTEGER REFERENCES people(id), total REAL)");
        t.check(Arrays.asList(db.getTables()).containsAll(Arrays.asList("people", "orders")), "getTables lists user tables");
        t.check(db.getTablesAsJson().get(0).getAsJsonObject().has("table_name"), "getTablesAsJson exposes table_name");
        t.check(!db.hasTable("missing_table"), "hasTable(false) for unknown table");
        JsonObject columns = db.getColumnsAsJson("people");
        t.check(columns.has("id") && columns.has("name") && columns.has("score") && columns.has("nick"),
                "getColumnsAsJson lists every column");
        t.check(columns.getAsJsonObject("id").get("autoincrement").getAsBoolean(), "getColumnsAsJson flags AUTOINCREMENT");
        t.equal(db.getColumns("orders").length, 3, "getColumns returns migration columns");
        JsonObject foreign = db.foreingKeys("orders");
        t.check(foreign.has("person_id"), "foreingKeys(table) detects REFERENCES");
        t.check(db.foreingKeys().has("orders"), "foreingKeys() groups by table");
        t.check(db.length() > 0, "length() returns the SQLite file size");
    }

    private static void sqlFile(TestKit t, SQLite db) throws Exception {
        File sql = TestKit.tempFile("database-api", ".sql");
        Files.write(sql.toPath(), "INSERT INTO people (name, score) VALUES ('FromFile', 1)".getBytes(StandardCharsets.UTF_8));
        db.tryExecuteFile(sql);
        t.equal(db.executeAsJson("SELECT name FROM people WHERE name = ?", "FromFile").size(), 1, "tryExecuteFile runs SQL from disk");
        t.check(!db.executeFile(new File(sql.getParentFile(), "missing-" + System.nanoTime() + ".sql")),
                "executeFile returns false for a missing file");
    }

    private static void reconnect(TestKit t, SQLite db) throws Exception {
        db.tryDisconnect();
        t.check(!db.isConnected(), "tryDisconnect closes the connection");
        t.check(db.executeAsJson("SELECT * FROM people") == null && !db.isConnected(),
                "After tryDisconnect a query fails and nothing reconnects");
        t.check(!db.tryReconnect() && !db.isConnected(), "tryReconnect does not reopen a connection closed on purpose");
        db.tryConnect();
        db.getConnection().close(); // lost, not disconnected
        t.equal(db.executeAsJson("SELECT * FROM people").size(), 5, "Auto-reconnect retries the query after a lost connection");
        t.check(db.isConnected(), "Auto-reconnect reopened the connection");
        db.setAutoreconnect(false);
        db.getConnection().close();
        t.rejects(SQLException.class, () -> db.tryExecuteUpdate("DELETE FROM people WHERE id = ?", 1),
                "setAutoreconnect(false) surfaces the closed connection");
        t.check(db.tryReconnect() && db.isConnected(), "tryReconnect reopens a lost connection");
        t.check(!db.tryReconnect(), "tryReconnect returns false when already connected");
        db.setAutoreconnect(true);
    }

    /** SQLite enforces foreign keys unless the connection properties turn them off. */
    private static void foreignKeysByDefault(TestKit t, SQLite db) throws Exception {
        t.equal(db.tryExecuteAsJson("PRAGMA foreign_keys").get(0).getAsJsonObject().get("foreign_keys").getAsInt(), 1,
                "SQLite connections enforce foreign keys by default");
        db.tryExecuteVoid("CREATE TABLE fk_parent (id INTEGER PRIMARY KEY)");
        db.tryExecuteVoid("CREATE TABLE fk_child (id INTEGER PRIMARY KEY, parent_id INTEGER REFERENCES fk_parent(id) "
                + "ON DELETE CASCADE)");
        db.tryExecuteUpdate("INSERT INTO fk_parent (id) VALUES (1)");
        db.tryExecuteUpdate("INSERT INTO fk_child (id, parent_id) VALUES (1, 1)");
        t.rejects(SQLException.class, () -> db.tryExecuteUpdate("INSERT INTO fk_child (id, parent_id) VALUES (2, 99)"),
                "an orphan row is rejected");
        db.tryExecuteUpdate("DELETE FROM fk_parent WHERE id = 1");
        t.equal(db.tryExecuteAsJson("SELECT id FROM fk_child").size(), 0, "ON DELETE CASCADE removes the children");

        db.tryReconnect();
        t.rejects(SQLException.class, () -> db.tryExecuteUpdate("INSERT INTO fk_child (id, parent_id) VALUES (3, 99)"),
                "enforcement survives tryReconnect()");

        java.util.Properties off = new java.util.Properties();
        off.setProperty("foreign_keys", "false");
        SQLite loose = new SQLite(":memory:");
        loose.tryConnect(off);
        try {
            t.equal(loose.tryExecuteAsJson("PRAGMA foreign_keys").get(0).getAsJsonObject().get("foreign_keys").getAsInt(), 0,
                    "foreign_keys=false in the properties turns enforcement off");
            loose.tryExecuteVoid("CREATE TABLE p (id INTEGER PRIMARY KEY)");
            loose.tryExecuteVoid("CREATE TABLE c (id INTEGER PRIMARY KEY, p_id INTEGER REFERENCES p(id))");
            t.succeeds(() -> loose.tryExecuteUpdate("INSERT INTO c (id, p_id) VALUES (1, 99)"),
                    "with enforcement off an orphan row is accepted");
        } finally {
            loose.tryDisconnect();
        }

        java.util.Properties other = new java.util.Properties();
        other.setProperty("busy_timeout", "1000");
        SQLite withProps = new SQLite(":memory:");
        withProps.tryConnect(other);
        try {
            t.equal(withProps.tryExecuteAsJson("PRAGMA foreign_keys").get(0).getAsJsonObject().get("foreign_keys").getAsInt(), 1,
                    "properties without foreign_keys keep enforcement on");
            t.check(!other.containsKey("foreign_keys"), "the caller's properties are not changed");
        } finally {
            withProps.tryDisconnect();
        }

        db.tryExecuteUpdate("INSERT INTO fk_parent (id) VALUES (5)");
        db.tryExecuteUpdate("INSERT INTO fk_child (id, parent_id) VALUES (5, 5)");
        db.tryExecuteVoid("CREATE TABLE fk_restrict (id INTEGER PRIMARY KEY, parent_id INTEGER REFERENCES fk_parent(id))");
        db.tryExecuteUpdate("INSERT INTO fk_restrict (id, parent_id) VALUES (1, 5)");
        t.rejects(SQLException.class, () -> db.tryExecuteUpdate("DELETE FROM fk_parent WHERE id = 5"),
                "deleting a referenced parent without ON DELETE is rejected");
        db.tryExecuteVoid("DROP TABLE fk_restrict");
        db.tryExecuteVoid("DROP TABLE fk_child");
        db.tryExecuteVoid("DROP TABLE fk_parent");
    }

    private static void cleanup(TestKit t, SQLite db) throws Exception {
        // the parent sorts first: with foreign keys enforced it could not be dropped while the child row exists
        db.tryExecuteVoid("CREATE TABLE a_parent (id INTEGER PRIMARY KEY)");
        db.tryExecuteVoid("CREATE TABLE b_child (id INTEGER PRIMARY KEY, parent_id INTEGER REFERENCES a_parent(id))");
        db.tryExecuteUpdate("INSERT INTO a_parent (id) VALUES (1)");
        db.tryExecuteUpdate("INSERT INTO b_child (id, parent_id) VALUES (1, 1)");
        db.dropAllTables();
        t.equal(db.getTables().length, 0, "dropAllTables removes every table");
    }
}
