package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelListenerAdapter;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.query.QueryModel;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;

/**
 * Hostile input and hostile situations: what a malicious client can send through {@code QueryModel.query(JsonObject)}
 * and the Query API, and what a careless caller or a broken network can do to models, listeners, transactions and
 * migrations.
 *
 * <p>Every check states the <b>safe</b> behaviour. A failing check is a flaw of the library, not of the test: the
 * text after {@code |} says what happened. Each check is isolated, so one flaw never hides another.</p>
 *
 * <p>Arguments: none for SQLite (a temporary file, so a second connection sees the same data), {@code postgres} or
 * {@code mysql} as in {@link TestKit#open(String[])}.</p>
 */
public final class MaliciousInputTest {

    static final String SECRET = "hunter2-SECRET";

    @Table("mi_people")
    public static class Person extends ModelSerial<Person> {

        @Column("name")
        public String name;

        @Column("age")
        public Integer age;

        @Column("born")
        public java.util.Date born;

        @Column("team_id")
        public Long teamId;

        @Column(value = "secret", select = false)
        public String secret;
    }

    @Table("mi_nodes")
    public static class Node extends ModelSerial<Node> {

        @Column("label")
        public String label;

        @Column(value = "parent_id", foreign = "mi_nodes", key = "id", foreignKey = Node.class)
        public Node parent;
    }

    @Table("mi_events")
    public static class Event extends ModelSerial<Event> {

        @Column("name")
        public String name;
    }

    @Table("mi_audit")
    public static class Audit extends ModelSerial<Audit> {

        @Column("what")
        public String what;
    }

    @Table("mi_numbers")
    public static class Numbers extends ModelSerial<Numbers> {

        @Column("nums")
        public Integer[] nums;
    }

    @Table("mi_missing")
    public static class Missing extends ModelSerial<Missing> {

        @Column("not_there")
        public String notThere;
    }

    @Table("mi_nullable")
    public static class Nullable extends ModelSerial<Nullable> {

        @Column("name")
        public String name;
    }

    @Table("mi_nullable")
    public static class NotNullable extends ModelSerial<NotNullable> {

        @Column(value = "name", notnull = true, defaultValue = "''")
        public String name;
    }

    private static final String[] TABLES = {"mi_audit", "mi_events", "mi_numbers", "mi_missing", "mi_nullable",
        "mi_tx", "mi_overflow", "mi_nodes", "mi_people"};

    private final TestKit t;
    private final Database db;
    private final String[] args;
    private final String target;
    private final File file;

    private MaliciousInputTest(TestKit t, Database db, String[] args, File file) {
        this.t = t;
        this.db = db;
        this.args = args;
        this.target = TestKit.target(args);
        this.file = file;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("MaliciousInputTest " + target);
        File file = "sqlite".equals(target) ? TestKit.tempFile("malicious", ".db") : null;
        Database db = file != null ? TestKit.file(file) : TestKit.open(args);
        MaliciousInputTest test = new MaliciousInputTest(t, db, args, file);
        try {
            test.dropTables();
            Migration.migrate(db, Person.class, Node.class, Event.class, Audit.class);
            for (int i = 1; i <= 20; i++) {
                Person person = new Person();
                person.setDatabase(db);
                person.name = "person " + i;
                person.age = i;
                person.born = new java.util.Date(1_700_000_000_000L + i * 86_400_000L);
                person.teamId = (long) (i % 3);
                person.secret = i == 7 ? SECRET : "plain-" + i;
                person.tryInsert();
            }
            test.paging();
            test.sizeAndDepth();
            test.operators();
            test.oddValues();
            test.groupBy();
            test.hiddenColumns();
            test.models();
            test.listeners();
            test.transactions();
            test.migrations();
        } finally {
            TestKit.quietly(test::dropTables);
            TestKit.quietly(db::tryDisconnect);
        }
        t.done();
    }

    // ------------------------------------------------------------------ helpers

    private boolean postgres() {
        return "postgres".equals(target);
    }

    private boolean mysql() {
        return "mysql".equals(target);
    }

    private boolean sqlite() {
        return "sqlite".equals(target);
    }

    private void dropTables() {
        for (String table : TABLES) {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS " + table + (postgres() ? " CASCADE" : "")));
        }
    }

    /** A second connection to the same database. */
    private Database another() throws Exception {
        return file != null ? TestKit.file(file) : TestKit.open(args);
    }

    /**
     * Runs one isolated check: the body returns {@code null} when the behaviour is safe, or what went wrong.
     * Anything thrown (errors included) is a failure of this check only.
     */
    private void check(String text, Callable<String> body) {
        String problem;
        try {
            problem = body.call();
        } catch (Throwable error) {
            problem = "threw " + firstLine(error);
        }
        t.check(problem == null, target + " " + text + (problem == null ? "" : " | " + problem));
        recover();
    }

    /** Leaves the connection usable for the next check (PostgreSQL aborts the transaction after an error). */
    private void recover() {
        TestKit.quietly(() -> {
            if (!db.isConnected()) {
                db.tryReconnect();
            }
        });
        TestKit.quietly(() -> db.getConnection().rollback());
    }

    private static String firstLine(Throwable error) {
        String text = error.getClass().getSimpleName() + ": " + error.getMessage();
        int line = text.indexOf('\n');
        text = line < 0 ? text : text.substring(0, line);
        return text.length() > 220 ? text.substring(0, 220) + "…" : text;
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    /** Runs the action and returns what it printed on the standard error stream (the library's warnings). */
    static String warnings(Callable<?> action) throws Exception {
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, "UTF-8"));
        try {
            action.call();
        } finally {
            System.setErr(original);
        }
        return captured.toString("UTF-8");
    }

    private ModelList<Person> run(JsonObject request) throws Exception {
        ModelList<Person>[] result = new ModelList[1];
        warnings(() -> result[0] = db.query(Person.class).query(request).tryGet());
        return result[0];
    }

    private static String ids(List<? extends ModelSerial> models) {
        StringBuilder sb = new StringBuilder();
        for (ModelSerial model : models) {
            sb.append(sb.length() == 0 ? "" : ",").append(model.id);
        }
        return sb.toString();
    }

    private static JsonObject inList(int size) {
        JsonArray values = new JsonArray();
        for (int i = 0; i < size; i++) {
            values.add(i);
        }
        JsonObject operator = new JsonObject();
        operator.add("in", values);
        JsonObject where = new JsonObject();
        where.add("age", operator);
        JsonObject request = new JsonObject();
        request.add("where", where);
        return request;
    }

    // ------------------------------------------------------------------ JSON paging

    private void paging() {
        check("JSON page x pageSize that overflows a long is ignored with a warning (no exception, no wrap to offset 0)", () -> {
            for (String request : new String[]{"{\"page\":4611686018427387905,\"pageSize\":4}",
                "{\"page\":4611686018427387905,\"pageSize\":2}", "{\"page\":15,\"pageSize\":9223372036854775806}"}) {
                int[] rows = {-1};
                String warned = warnings(() -> {
                    QueryModel<Person> query = db.query(Person.class).query(json(request));
                    query.toString();
                    rows[0] = query.tryGet().size();
                    return null;
                });
                if (!warned.contains("page") && rows[0] != 0) {
                    return request + " returned " + rows[0] + " rows and printed no warning";
                }
            }
            return null;
        });
        check("limit(max, json) applies the cap before computing the offset (page 2 of 5 rows is ids 6-10)", () -> {
            String got = ids(db.query(Person.class).orderBy("id", "ASC")
                    .limit(5, json("{\"page\":2,\"pageSize\":1000}")).tryGet());
            return "6,7,8,9,10".equals(got) ? null : "returned ids [" + got + "]";
        });
    }

    // ------------------------------------------------------------------ size and depth

    private void sizeAndDepth() {
        check("a JSON where nested 3000 levels deep neither overflows the stack nor throws", () -> {
            JsonElement element = json("{\"age\":1}");
            for (int i = 0; i < 3000; i++) {
                JsonObject group = new JsonObject();
                JsonArray list = new JsonArray();
                list.add(element);
                group.add("or", list);
                element = group;
            }
            JsonObject request = new JsonObject();
            request.add("where", element);
            run(request);
            return null;
        });
        check("a JSON \"or\" list of 5000 conditions does not throw", () -> {
            JsonArray list = new JsonArray();
            for (int i = 0; i < 5000; i++) {
                JsonObject condition = new JsonObject();
                condition.addProperty("age", i);
                list.add(condition);
            }
            JsonObject or = new JsonObject();
            or.add("or", list);
            JsonObject request = new JsonObject();
            request.add("where", or);
            int rows = run(request).size();
            return rows == 20 ? null : "returned " + rows + " rows";
        });
        check("a JSON IN list of 30 000 values runs in under 3 s", () -> {
            long start = System.nanoTime();
            int rows = run(inList(30_000)).size();
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (rows != 20) {
                return "returned " + rows + " rows";
            }
            return ms < 3000 ? null : "took " + ms + " ms";
        });
        check("a JSON IN list of 70 000 values neither throws nor takes over 5 s", () -> {
            long start = System.nanoTime();
            run(inList(70_000));
            long ms = (System.nanoTime() - start) / 1_000_000;
            return ms < 5000 ? null : "took " + ms + " ms";
        });
        check("a 1 MB LIKE pattern from JSON does not throw", () -> {
            JsonObject operator = new JsonObject();
            operator.addProperty("like", "%" + "x".repeat(1_000_000) + "%");
            JsonObject where = new JsonObject();
            where.add("name", operator);
            JsonObject request = new JsonObject();
            request.add("where", where);
            run(request);
            return null;
        });
    }

    // ------------------------------------------------------------------ operators

    private void operators() {
        check("JSON operators that do not fit the column type are ignored with a warning, not sent to the database", () -> {
            List<String> failures = new ArrayList<>();
            List<String> requests = new ArrayList<>();
            // values that convert to the column type, so only the operator is wrong
            requests.add("{\"where\":{\"age\":{\"like\":\"1\"}}}");
            requests.add("{\"where\":{\"born\":{\"like\":\"2023-11-15T00:00:00.000\"}}}");
            requests.add("{\"where\":{\"team_id\":{\"not like\":2}}}");
            if (postgres()) {
                requests.add("{\"where\":{\"born\":{\"~\":\"2023-11-15T00:00:00.000\"}}}");
                requests.add("{\"where\":{\"age\":{\"ilike\":3}}}");
                requests.add("{\"where\":{\"age\":{\"similar to\":\"1\"}}}");
            }
            if (mysql()) {
                requests.add("{\"where\":{\"born\":{\"regexp\":\"2023-11-15T00:00:00.000\"}}}");
            }
            for (String request : requests) {
                try {
                    run(json(request));
                } catch (Exception error) {
                    failures.add(request + " -> " + firstLine(error));
                    recover();
                }
            }
            return failures.isEmpty() ? null : String.join(" ; ", failures);
        });
        if (sqlite()) {
            check("JSON REGEXP and MATCH, which plain SQLite cannot run, are ignored with a warning", () -> {
                List<String> failures = new ArrayList<>();
                for (String request : new String[]{"{\"where\":{\"name\":{\"regexp\":\"^p\"}}}",
                    "{\"where\":{\"name\":{\"match\":\"person\"}}}"}) {
                    try {
                        run(json(request));
                    } catch (Exception error) {
                        failures.add(request + " -> " + firstLine(error));
                    }
                }
                return failures.isEmpty() ? null : String.join(" ; ", failures);
            });
        }
        if (postgres() || mysql()) {
            check("a malformed regular expression from JSON does not abort the query", () -> {
                run(json(postgres() ? "{\"where\":{\"name\":{\"~\":\"(\"}}}" : "{\"where\":{\"name\":{\"regexp\":\"(\"}}}"));
                return null;
            });
        }
    }

    // ------------------------------------------------------------------ odd values

    private void oddValues() {
        check("a NUL character in a JSON value does not abort the query", () -> {
            run(json("{\"where\":{\"name\":\"person\\u00001\"}}"));
            return null;
        });
        check("a huge number for a date column in JSON does not abort the query", () -> {
            run(json("{\"where\":{\"born\":9223372036854775806}}"));
            run(json("{\"where\":{\"born\":{\">\":-9223372036854775806}}}"));
            return null;
        });
        check("Model.set leaves dates outside the years 1 to 9999 empty instead of failing when saved", () -> {
            Person person = new Person();
            person.setDatabase(db);
            person.name = "far";
            person.set(json("{\"born\":9223372036854775807}"));
            java.util.Date fromNumber = person.born;
            person.set(json("{\"born\":\"10000-01-01\"}"));
            java.util.Date fromText = person.born;
            if (fromNumber != null || fromText != null) {
                return "kept " + fromNumber + " and " + fromText;
            }
            person.tryInsert();
            Long id = person.id;
            TestKit.quietly(person::tryDelete); // the other checks count the 20 people of the seed
            return id == null ? "not saved" : null;
        });
        check("JSON numbers that do not fit the column are ignored, never wrapped (score 2^64+1 does not match 1)", () -> {
            int rows = run(json("{\"where\":{\"age\":18446744073709551617}}")).size();
            return rows == 1 ? "matched age 1" : null;
        });
    }

    // ------------------------------------------------------------------ groupBy

    private void groupBy() {
        check("JSON groupBy without select does not abort the query", () -> {
            run(json("{\"groupBy\":\"team_id\"}"));
            return null;
        });
        check("JSON groupBy with orderBy of a column that is not grouped does not abort the query", () -> {
            run(json("{\"groupBy\":\"team_id\",\"orderBy\":\"name\"}"));
            return null;
        });
        check("JSON groupBy with select of the grouped column returns one row per group", () -> {
            int rows = run(json("{\"groupBy\":[\"team_id\"],\"select\":[\"team_id\"]}")).size();
            return rows == 3 ? null : "returned " + rows + " rows";
        });
    }

    // ------------------------------------------------------------------ hidden columns

    private void hiddenColumns() {
        check("JSON where, orderBy, groupBy and select ignore a select=false column", () -> {
            String warned = warnings(() -> db.query(Person.class).query(json(
                    "{\"where\":{\"secret\":\"" + SECRET + "\"},\"orderBy\":\"secret\",\"groupBy\":\"secret\",\"select\":[\"secret\"]}"))
                    .toString());
            String sql = db.query(Person.class).query(json("{\"where\":{\"secret\":\"x\"},\"orderBy\":\"secret\"}")).toString();
            return sql.contains("secret") ? "the SQL uses the column: " + sql : warned.contains("secret") ? null : "no warning";
        });
    }

    // ------------------------------------------------------------------ models

    private void models() {
        check("toJson of a model that references itself does not overflow the stack (the cycle is written as its id)", () -> {
            Node node = new Node();
            node.id = 42L;
            node.label = "self";
            node.parent = node;
            String json = node.toJson().toString();
            return json.contains("\"parent_id\":{\"id\":42}") ? null : "wrote " + json;
        });
        check("toJson of two models that reference each other does not overflow the stack (no id: the cycle is null)", () -> {
            Node a = new Node();
            Node b = new Node();
            a.label = "a";
            b.label = "b";
            a.parent = b;
            b.parent = a;
            JsonObject json = a.toJson();
            JsonElement back = json.getAsJsonObject("parent_id").get("parent_id");
            return back != null && back.isJsonNull() ? null : "wrote " + json;
        });
        check("first() returns null, without NullPointerException, when the query fails", () -> {
            db.tryExecuteVoid("CREATE TABLE IF NOT EXISTS mi_missing (id INTEGER)");
            Missing found = db.query(Missing.class).first();
            return found == null ? null : "returned " + found;
        });
        check("an array field reads a plain (non-JSON) column value as a one-element array", () -> {
            String id = postgres() ? "id BIGSERIAL PRIMARY KEY" : mysql() ? "id BIGINT AUTO_INCREMENT PRIMARY KEY"
                    : "id INTEGER PRIMARY KEY AUTOINCREMENT";
            String time = postgres() ? "TIMESTAMP" : mysql() ? "DATETIME" : "TEXT";
            db.tryExecuteVoid("CREATE TABLE mi_numbers (" + id + ", nums INTEGER, created " + time + ", updated " + time + ")");
            db.tryExecuteUpdate("INSERT INTO mi_numbers (nums) VALUES (5)");
            Numbers row = db.query(Numbers.class).tryFirst();
            String got = row == null ? "no row" : java.util.Arrays.toString(row.nums);
            return "[5]".equals(got) ? null : "read " + got;
        });
        if (sqlite()) {
            check("the next id after Long.MAX_VALUE is never a negative number", () -> {
                db.tryExecuteVoid("CREATE TABLE mi_overflow (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT)");
                db.tryExecuteUpdate("INSERT INTO mi_overflow (id, name) VALUES (?, 'last')", Long.MAX_VALUE);
                Long next = db.getNextSequecialId("mi_overflow", "id");
                Long reserved = db.getNextSequecialIdAndIncrement("mi_overflow", "id");
                if (next != null && next < 0) {
                    return "getNextSequecialId returned " + next;
                }
                return reserved != null && reserved < 0 ? "getNextSequecialIdAndIncrement returned " + reserved : null;
            });
        }
    }

    // ------------------------------------------------------------------ listeners

    private void listeners() {
        check("a listener that removes itself while it runs does not break the insert", () -> {
            ModelListenerAdapter<Event>[] self = new ModelListenerAdapter[1];
            self[0] = new ModelListenerAdapter<Event>() {
                @Override
                public void onInsert(Event model) {
                    Model.removeListener(Event.class, self[0]);
                }
            };
            Model.addListener(Event.class, self[0]);
            try {
                Event event = new Event();
                event.setDatabase(db);
                event.name = "once";
                event.tryInsert();
                return event.id == null ? "not inserted" : null;
            } finally {
                Model.LISTENERS.remove(Event.class);
            }
        });
        check("a listener that registers another listener while it runs does not break the insert", () -> {
            Model.addListener(Event.class, new ModelListenerAdapter<Event>() {
                @Override
                public void afterInsert(Event model) {
                    Model.addListener(Event.class, new ModelListenerAdapter<Event>() {
                    });
                }
            });
            try {
                Event event = new Event();
                event.setDatabase(db);
                event.name = "adder";
                event.tryInsert();
                return event.id == null ? "not inserted" : null;
            } finally {
                Model.LISTENERS.remove(Event.class);
            }
        });
        check("a listener writing through a SynchronizedDatabase does not deadlock with a transaction on it", () -> {
            SynchronizedDatabase shared = new SynchronizedDatabase(another());
            CountDownLatch inListener = new CountDownLatch(1);
            CountDownLatch inTransaction = new CountDownLatch(1);
            Model.addListener(Event.class, new ModelListenerAdapter<Event>() {
                @Override
                public void onInsert(Event model) {
                    if ("A".equals(model.name)) {
                        inListener.countDown();
                        try {
                            inTransaction.await();
                            Thread.sleep(200);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                        Audit audit = new Audit();
                        audit.setDatabase(shared);
                        audit.what = "audit of " + model.name;
                        audit.insert();
                    }
                }
            });
            Thread a = new Thread(() -> {
                Event event = new Event();
                event.setDatabase(shared);
                event.name = "A";
                event.insert();
            });
            Thread b = new Thread(() -> {
                try {
                    inListener.await();
                    shared.executeTransaction(tx -> {
                        inTransaction.countDown();
                        Thread.sleep(100);
                        Event event = new Event();
                        event.setDatabase(shared);
                        event.name = "B";
                        event.tryInsert();
                    });
                } catch (Exception ignored) {
                    // the check only looks at whether both threads finish
                }
            });
            a.setDaemon(true);
            b.setDaemon(true);
            a.start();
            b.start();
            a.join(5000);
            b.join(5000);
            boolean stuck = a.isAlive() || b.isAlive();
            Model.LISTENERS.remove(Event.class);
            if (!stuck) {
                shared.tryDisconnect();
            }
            return stuck ? "both threads still blocked after 5 s (listener lock vs database lock)" : null;
        });
    }

    // ------------------------------------------------------------------ transactions

    private void transactions() {
        if (sqlite()) {
            return;
        }
        check("a transaction whose connection drops in the middle is not committed by halves", () -> {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS mi_tx"));
            db.tryExecuteVoid(postgres() ? "CREATE TABLE mi_tx (id BIGSERIAL PRIMARY KEY, name TEXT)"
                    : "CREATE TABLE mi_tx (id BIGINT AUTO_INCREMENT PRIMARY KEY, name TEXT)");
            Database killer = another();
            String error = null;
            try {
                db.executeTransaction(tx -> {
                    tx.tryExecuteUpdate("INSERT INTO mi_tx (name) VALUES ('first')");
                    long pid = tx.tryExecuteAsJson(postgres() ? "SELECT pg_backend_pid() AS p" : "SELECT CONNECTION_ID() AS p")
                            .get(0).getAsJsonObject().get("p").getAsLong();
                    if (postgres()) {
                        killer.tryExecuteAsJsonObject("SELECT pg_terminate_backend(?)", (int) pid);
                    } else {
                        killer.tryExecuteVoid("KILL " + pid);
                    }
                    Thread.sleep(300);
                    tx.tryExecuteUpdate("INSERT INTO mi_tx (name) VALUES ('second')");
                });
            } catch (Exception failed) {
                error = firstLine(failed);
            } finally {
                TestKit.quietly(killer::tryDisconnect);
            }
            recover();
            Database reader = another();
            StringBuilder rows = new StringBuilder();
            try {
                for (JsonElement row : reader.tryExecuteAsJson("SELECT name FROM mi_tx ORDER BY id")) {
                    rows.append(rows.length() == 0 ? "" : ",").append(row.getAsJsonObject().get("name").getAsString());
                }
            } finally {
                reader.tryDisconnect();
            }
            String saved = rows.toString();
            if (saved.isEmpty() || "first,second".equals(saved)) {
                return null;
            }
            return "only [" + saved + "] was saved" + (error == null ? " and executeTransaction reported success" : " (" + error + ")");
        });
        check("a transaction started after the connection was lost while idle reconnects and saves everything", () -> {
            db.tryExecuteVoid("DELETE FROM mi_tx");
            Database killer = another();
            try {
                long pid = db.tryExecuteAsJson(postgres() ? "SELECT pg_backend_pid() AS p" : "SELECT CONNECTION_ID() AS p")
                        .get(0).getAsJsonObject().get("p").getAsLong();
                if (postgres()) {
                    killer.tryExecuteAsJsonObject("SELECT pg_terminate_backend(?)", (int) pid);
                } else {
                    killer.tryExecuteVoid("KILL " + pid);
                }
                Thread.sleep(300);
                db.executeTransaction(tx -> {
                    tx.tryExecuteUpdate("INSERT INTO mi_tx (name) VALUES ('one')");
                    tx.tryExecuteUpdate("INSERT INTO mi_tx (name) VALUES ('two')");
                });
                StringBuilder rows = new StringBuilder();
                for (JsonElement row : killer.tryExecuteAsJson("SELECT name FROM mi_tx ORDER BY id")) {
                    rows.append(rows.length() == 0 ? "" : ",").append(row.getAsJsonObject().get("name").getAsString());
                }
                return "one,two".equals(rows.toString()) ? null : "saved [" + rows + "]";
            } finally {
                TestKit.quietly(killer::tryDisconnect);
            }
        });
    }

    // ------------------------------------------------------------------ migrations

    private void migrations() {
        check("making a column NOT NULL over existing NULLs either fills the default or fails leaving the table intact", () -> {
            Migration.migrate(db, Nullable.class);
            db.tryExecuteUpdate("INSERT INTO mi_nullable (name) VALUES (NULL)");
            db.tryExecuteUpdate("INSERT INTO mi_nullable (name) VALUES ('kept')");
            try {
                warnings(() -> {
                    Migration.migrate(db, true, true, NotNullable.class);
                    return null;
                });
            } catch (Exception failed) {
                recover();
                JsonArray rows = db.tryExecuteAsJson("SELECT name FROM mi_nullable ORDER BY id");
                return rows.size() == 2 ? null : "after the failure the table has " + rows;
            }
            JsonArray rows = db.tryExecuteAsJson("SELECT name FROM mi_nullable ORDER BY id");
            String first = rows.get(0).getAsJsonObject().get("name").isJsonNull() ? null
                    : rows.get(0).getAsJsonObject().get("name").getAsString();
            return rows.size() == 2 && "".equals(first) ? null : "after the migration the table has " + rows;
        });
        check("with the Turkish locale as default, migrating an unchanged model changes nothing", () -> {
            Locale original = Locale.getDefault();
            List<String> statements = new ArrayList<>();
            DatabaseListener previous = Database.DEFAULT_LISTENER;
            try {
                Locale.setDefault(new Locale("tr", "TR"));
                Database.DEFAULT_LISTENER = (query, database) -> {
                    String sql = query.trim().toUpperCase(Locale.ROOT);
                    if (sql.startsWith("ALTER") || sql.startsWith("CREATE") || sql.startsWith("DROP") || sql.contains("__MIGRATION")) {
                        statements.add(query.split("\t")[0]);
                    }
                };
                warnings(() -> {
                    Migration.migrate(db, true, true, Person.class, Node.class);
                    return null;
                });
            } finally {
                Database.DEFAULT_LISTENER = previous;
                Locale.setDefault(original);
            }
            return statements.isEmpty() ? null : "ran " + statements;
        });
    }
}
