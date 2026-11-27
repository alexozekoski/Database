package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.query.QueryModel;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Brute force: thousands of random JSON queries and random model bodies, a random walk through six versions of a
 * model's schema, many threads on {@link SynchronizedDatabase} and {@link PoolDatabase}, and very large values.
 *
 * <p>Every check states what must hold however the input is chosen; a failure lists the distinct problems found with
 * one example each. The random generator is seeded ({@code -Dtests.brute.seed}, default 2026) so a failure can be
 * replayed; {@code -Dtests.brute.cases} scales the number of random cases (default 5000).</p>
 *
 * <p>Arguments: none for SQLite (a temporary file), {@code postgres} or {@code mysql} as in
 * {@link TestKit#open(String[])}.</p>
 */
public final class BruteForceTest {

    @Table("bf_teams")
    public static class Team extends ModelSerial<Team> {

        @Column("title")
        public String title;
    }

    @Table("bf_people")
    public static class Person extends ModelSerial<Person> {

        @Column("name")
        public String name;

        @Column("age")
        public Integer age;

        @Column("score")
        public Double score;

        @Column("small")
        public Short small;

        @Column("active")
        public Boolean active;

        @Column("born")
        public java.util.Date born;

        @Column("day")
        public java.sql.Date day;

        @Column("clock")
        public java.sql.Time clock;

        @Column(value = "tags", listType = String.class)
        public List<String> tags;

        @Column("codes")
        public Integer[] codes;

        @Column("meta")
        public JsonObject meta;

        @Column("kind")
        public Kind kind;

        @Column(value = "team_id", foreign = "bf_teams", key = "id")
        public Long teamId;

        @Column(value = "notes", text = true)
        public String notes;
    }

    public enum Kind {
        RED, GREEN
    }

    @Table("bf_walk")
    public static class W1 extends ModelSerial<W1> {

        @Column(value = "name", varchar = 80)
        public String name;

        @Column("age")
        public Integer age;

        @Column(value = "email", unique = true)
        public String email;
    }

    @Table("bf_walk")
    public static class W2 extends ModelSerial<W2> {

        @Column(value = "name", text = true)
        public String name;

        @Column("age")
        public Long age;

        @Column("email")
        public String email;

        @Column(value = "city", defaultValue = "'x'")
        public String city;
    }

    @Table("bf_walk")
    public static class W3 extends ModelSerial<W3> {

        @Column(value = "full_name", oldValue = "name")
        public String name;

        @Column(value = "age", notnull = true, defaultValue = "0")
        public Integer age;

        @Column(value = "email", unique = true)
        public String email;

        @Column("score")
        public Double score;
    }

    @Table("bf_walk")
    public static class W4 extends ModelSerial<W4> {

        @Column("full_name")
        public String name;

        @Column("age")
        public String age;

        @Column("city")
        public String city;

        @Column(value = "flag", defaultValue = "false")
        public Boolean flag;

        @Column("email")
        public String email;
    }

    @Table("bf_walk")
    public static class W5 extends ModelSerial<W5> {

        @Column(value = "name", oldValue = "full_name")
        public String name;

        @Column("age")
        public Integer age;

        @Column(value = "email", index = true)
        public String email;
    }

    @Table("bf_walk")
    public static class W6 extends ModelSerial<W6> {

        @Column(value = "name", defaultValue = "''")
        public String name;

        @Column(value = "email", unique = true)
        public String email;

        @Column(value = "age", index = true)
        public Integer age;

        @Column(value = "score", numeric = 10, decimal = 2)
        public java.math.BigDecimal score;
    }

    @Table("bf_rows")
    public static class Row extends ModelSerial<Row> {

        @Column("name")
        public String name;

        @Column(value = "body", text = true)
        public String body;
    }

    private static final Class<?>[] WALK = {W1.class, W2.class, W3.class, W4.class, W5.class, W6.class};
    private static final String[] WALK_NAME = {"name", "name", "full_name", "full_name", "name", "name"};
    private static final String[] WALK_OLD = {"", "", "name", "", "full_name", ""};
    private static final String[] TABLES = {"bf_people", "bf_teams", "bf_walk", "bf_rows"};

    private final TestKit t;
    private final Database db;
    private final String[] args;
    private final String target;
    private final File file;
    private final long seed = Long.getLong("tests.brute.seed", 2026L);
    private final int cases = Integer.getInteger("tests.brute.cases", 5000);
    private final Random random = new Random(seed);

    private BruteForceTest(TestKit t, Database db, String[] args, File file) {
        this.t = t;
        this.db = db;
        this.args = args;
        this.target = TestKit.target(args);
        this.file = file;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("BruteForceTest " + target);
        File file = "sqlite".equals(target) ? TestKit.tempFile("brute", ".db") : null;
        Database db = file != null ? TestKit.file(file) : TestKit.open(args);
        BruteForceTest test = new BruteForceTest(t, db, args, file);
        try {
            test.dropTables();
            Migration.migrate(db, Team.class, Person.class, Row.class);
            db.tryExecuteUpdate("INSERT INTO bf_teams (title) VALUES ('core')");
            db.tryExecuteUpdate("INSERT INTO bf_teams (title) VALUES ('docs')");
            test.randomJsonQueries();
            test.randomModels();
            test.schemaWalk();
            test.synchronizedThreads();
            test.poolThreads();
            test.bigValues();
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

    private void dropTables() {
        for (String table : TABLES) {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS " + table + (postgres() ? " CASCADE" : "")));
        }
    }

    private Database another() throws Exception {
        return file != null ? TestKit.file(file) : TestKit.open(args);
    }

    private JsonObject poolConfig() {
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

    private void recover() {
        TestKit.quietly(() -> {
            if (!db.isConnected()) {
                db.tryReconnect();
            }
        });
        TestKit.quietly(() -> db.getConnection().rollback());
    }

    private static String kind(Throwable error) {
        String text = error.getClass().getSimpleName() + ": " + error.getMessage();
        int line = text.indexOf('\n');
        text = (line < 0 ? text : text.substring(0, line)).replaceAll("[0-9]+", "N");
        return text.length() > 160 ? text.substring(0, 160) : text;
    }

    /** Distinct problems with their count and first example, for one failure message. */
    private static final class Problems {

        final Map<String, Integer> count = new LinkedHashMap<>();
        final Map<String, String> example = new LinkedHashMap<>();

        void add(String kind, String sample) {
            count.merge(kind, 1, Integer::sum);
            example.putIfAbsent(kind, sample.length() > 300 ? sample.substring(0, 300) + "…" : sample);
        }

        boolean isEmpty() {
            return count.isEmpty();
        }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (Map.Entry<String, Integer> entry : count.entrySet()) {
                if (shown++ == 6) {
                    sb.append(" ; … ").append(count.size() - 6).append(" more kinds");
                    break;
                }
                sb.append(sb.length() == 0 ? "" : " ; ").append(entry.getValue()).append("x ").append(entry.getKey())
                        .append(" e.g. ").append(example.get(entry.getKey()));
            }
            return sb.toString();
        }
    }

    // ------------------------------------------------------------------ random JSON queries

    private static final String[] QUERY_KEYS = {"select", "where", "orderBy", "order_by", "groupBy", "limit", "offset",
        "page", "pageSize", "join", "WHERE"};
    private static final String[] WORDS = {"", "and", "or", "name", "age", "score", "small", "active", "born", "day",
        "clock", "tags", "codes", "meta", "kind", "team_id", "notes", "id", "bf_people.name", "bf_teams.title",
        "unknown", "name;--", "\"name\"", "in", "not in", "between", "like", "not like", "null", ">", "<=", "!=", "<>",
        "=", "is", "is null", "~", "glob", "regexp", "asc", "desc", "-name", "-age", "table", "type", "on", "bf_teams",
        "sqlite_master", "pg_user", "information_schema.tables", "left", "right", "inner", "full", "cross", "RED",
        "2026-02-29", "2024-02-29T10:00:00.000", "12:30:00", "25:61:00"};

    private JsonElement randomValue(int depth) {
        switch (random.nextInt(depth > 4 ? 8 : 12)) {
            case 0:
                return JsonNull.INSTANCE;
            case 1:
                return new JsonPrimitive(random.nextInt(200) - 100);
            case 2:
                return new JsonPrimitive(random.nextBoolean());
            case 3:
                return new JsonPrimitive(WORDS[random.nextInt(WORDS.length)]);
            case 4:
                return new JsonPrimitive(new java.math.BigDecimal("1e" + (random.nextInt(60) - 30)));
            case 5:
                return new JsonPrimitive(random.nextDouble() * 1e6);
            case 6:
                return new JsonPrimitive(Long.MAX_VALUE - random.nextInt(3));
            case 7:
                return new JsonPrimitive(-random.nextInt(5));
            case 8:
            case 9: {
                JsonObject object = new JsonObject();
                for (int i = random.nextInt(4); i > 0; i--) {
                    object.add(WORDS[random.nextInt(WORDS.length)], randomValue(depth + 1));
                }
                return object;
            }
            default: {
                JsonArray array = new JsonArray();
                for (int i = random.nextInt(4); i > 0; i--) {
                    array.add(randomValue(depth + 1));
                }
                return array;
            }
        }
    }

    private void randomJsonQueries() throws Exception {
        for (int i = 0; i < 10; i++) {
            Person person = new Person();
            person.setDatabase(db);
            person.name = "seed " + i;
            person.age = i;
            person.score = i * 1.5;
            person.active = i % 2 == 0;
            person.born = new java.util.Date(1_700_000_000_000L + i * 3_600_000L);
            person.tags = Arrays.asList("a", "b" + i);
            person.codes = new Integer[]{i, i + 1};
            person.kind = Kind.values()[i % 2];
            person.teamId = i % 3 == 0 ? null : (long) (1 + i % 2);
            person.tryInsert();
        }
        Problems build = new Problems();
        Problems run = new Problems();
        MaliciousInputTest.warnings(() -> {
            for (int c = 0; c < cases; c++) {
                JsonObject request = new JsonObject();
                for (int i = 1 + random.nextInt(4); i > 0; i--) {
                    request.add(QUERY_KEYS[random.nextInt(QUERY_KEYS.length)], randomValue(0));
                }
                QueryModel<Person> query;
                try {
                    query = db.query(Person.class).allowJsonJoins(Team.class).query(request);
                    query.toString();
                } catch (Throwable error) {
                    build.add(kind(error), request.toString());
                    continue;
                }
                try {
                    query.tryGet();
                } catch (Throwable error) {
                    run.add(kind(error), request.toString());
                    recover();
                }
            }
            return null;
        });
        t.check(build.isEmpty(), target + " " + cases + " random JSON queries never throw while being built (seed " + seed + ")"
                + (build.isEmpty() ? "" : " | " + build));
        t.check(run.isEmpty(), target + " " + cases + " random JSON queries never throw when run (seed " + seed + ")"
                + (run.isEmpty() ? "" : " | " + run));
    }

    // ------------------------------------------------------------------ random model bodies

    private static final String TEXT = "abcxyz019 .,;()*'\"`-+/%<>=!|&$#@?[]{}\\\n\téßçãü‮（😀";

    private String randomText(int max) {
        StringBuilder sb = new StringBuilder();
        for (int i = random.nextInt(max); i > 0; i--) {
            int at = random.nextInt(TEXT.length());
            sb.append(Character.isHighSurrogate(TEXT.charAt(at)) ? "😀" : Character.isLowSurrogate(TEXT.charAt(at)) ? "x" : String.valueOf(TEXT.charAt(at)));
        }
        return sb.toString();
    }

    private JsonElement randomField(String column) {
        if (random.nextInt(6) == 0 && !"team_id".equals(column)) {
            return randomValue(2); // anything at all; team_id stays a valid team so the foreign key holds
        }
        switch (column) {
            case "name":
            case "notes":
                return new JsonPrimitive(randomText(40));
            case "age":
                return new JsonPrimitive(random.nextInt());
            case "score":
                return new JsonPrimitive(random.nextGaussian() * Math.pow(10, random.nextInt(12)));
            case "small":
                return new JsonPrimitive(random.nextInt(65536) - 32768);
            case "active":
                return new JsonPrimitive(random.nextBoolean());
            case "born":
                return new JsonPrimitive(String.format(Locale.ROOT, "%04d-%02d-%02dT%02d:%02d:%02d.%03d", 1900 + random.nextInt(200),
                        1 + random.nextInt(12), 1 + random.nextInt(28), random.nextInt(24), random.nextInt(60), random.nextInt(60), random.nextInt(1000)));
            case "day":
                return new JsonPrimitive(String.format(Locale.ROOT, "%04d-%02d-%02d", 1900 + random.nextInt(200), 1 + random.nextInt(12), 1 + random.nextInt(28)));
            case "clock":
                return new JsonPrimitive(String.format(Locale.ROOT, "%02d:%02d:%02d", random.nextInt(24), random.nextInt(60), random.nextInt(60)));
            case "tags": {
                JsonArray array = new JsonArray();
                for (int i = random.nextInt(5); i > 0; i--) {
                    array.add(randomText(10));
                }
                return array;
            }
            case "codes": {
                JsonArray array = new JsonArray();
                for (int i = random.nextInt(5); i > 0; i--) {
                    array.add(random.nextInt());
                }
                return array;
            }
            case "meta": {
                JsonObject object = new JsonObject();
                object.addProperty(randomText(6), randomText(6));
                object.addProperty("n", random.nextInt(1000));
                return object;
            }
            case "kind":
                return new JsonPrimitive(random.nextBoolean() ? "RED" : "GREEN");
            default:
                return random.nextInt(4) == 0 ? JsonNull.INSTANCE : new JsonPrimitive(1 + random.nextInt(2));
        }
    }

    private void randomModels() throws Exception {
        String[] columns = {"name", "age", "score", "small", "active", "born", "day", "clock", "tags", "codes", "meta", "kind", "team_id", "notes"};
        String[] compared = {"name", "age", "score", "small", "active", "born", "day", "clock", "tags", "codes", "meta", "kind", "team_id", "notes"};
        Problems problems = new Problems();
        int count = Math.max(1, cases * 3 / 4);
        MaliciousInputTest.warnings(() -> {
            for (int c = 0; c < count; c++) {
                JsonObject body = new JsonObject();
                for (String column : columns) {
                    if (random.nextInt(3) > 0) {
                        body.add(column, randomField(column));
                    }
                }
                try {
                    Person person = new Person();
                    person.setDatabase(db);
                    person.set(body);
                    person.id = null;
                    person.tryInsert();
                    Person back = db.query(Person.class).where("id", person.id).tryFirst();
                    JsonObject written = person.toJson();
                    JsonObject read = back.toJson();
                    for (String column : compared) {
                        if (!Objects.equals(written.get(column), read.get(column))) {
                            problems.add(column + " changed on the way to the database", body + " wrote " + written.get(column) + " read " + read.get(column));
                            break;
                        }
                    }
                } catch (Throwable error) {
                    problems.add(kind(error), body.toString());
                    recover();
                }
            }
            return null;
        });
        t.check(problems.isEmpty(), target + " " + count + " random model bodies are saved and read back unchanged (seed " + seed + ")"
                + (problems.isEmpty() ? "" : " | " + problems));
    }

    // ------------------------------------------------------------------ schema walk

    private void schemaWalk() throws Exception {
        Migration.migrate(db, true, true, W1.class);
        for (int i = 1; i <= 40; i++) {
            W1 row = new W1();
            row.setDatabase(db);
            row.name = "person " + i;
            row.age = i;
            row.email = "p" + i + "@x.io";
            row.tryInsert();
        }
        List<String> ddl = new ArrayList<>();
        DatabaseListener previous = Database.DEFAULT_LISTENER;
        Database.DEFAULT_LISTENER = (query, database) -> {
            String sql = query.trim().toUpperCase(Locale.ROOT);
            if (sql.startsWith("ALTER") || sql.startsWith("CREATE") || sql.startsWith("DROP") || sql.contains("__MIGRATION")) {
                ddl.add(query.split("\t")[0]);
            }
        };
        Problems data = new Problems();
        Problems idempotent = new Problems();
        StringBuilder path = new StringBuilder("W1");
        int current = 0;
        boolean namesKept = true;
        try {
            for (int step = 0; step < 30 && data.count.size() < 4; step++) {
                int next = random.nextInt(WALK.length);
                namesKept &= WALK_NAME[next].equals(WALK_NAME[current]) || WALK_OLD[next].equals(WALK_NAME[current]);
                path.append(">W").append(next + 1);
                try {
                    migrateQuietly(WALK[next]);
                } catch (Throwable error) {
                    data.add("migration failed: " + kind(error), path.toString());
                    recover();
                    break;
                }
                current = next;
                JsonArray rows = db.tryExecuteAsJson("SELECT * FROM bf_walk ORDER BY id");
                if (rows.size() != 40) {
                    data.add("row count changed", path + " has " + rows.size() + " rows");
                }
                for (int i = 0; i < rows.size(); i++) {
                    JsonObject row = rows.get(i).getAsJsonObject();
                    long id = row.get("id").getAsLong();
                    JsonElement name = row.get(WALK_NAME[current]);
                    JsonElement age = row.get("age");
                    JsonElement email = row.get("email");
                    if (id != i + 1) {
                        data.add("ids changed", path + " row " + i + " has id " + id);
                    } else if (namesKept && (name == null || name.isJsonNull() || !name.getAsString().equals("person " + id))) {
                        data.add("names lost", path + " id " + id + " name " + name);
                    } else if (age == null || age.isJsonNull() || new java.math.BigDecimal(age.getAsString()).longValue() != id) {
                        data.add("ages lost", path + " id " + id + " age " + age);
                    } else if (email == null || email.isJsonNull() || !email.getAsString().equals("p" + id + "@x.io")) {
                        data.add("emails lost", path + " id " + id + " email " + email);
                    } else {
                        continue;
                    }
                    break;
                }
                ddl.clear();
                migrateQuietly(WALK[next]);
                if (!ddl.isEmpty()) {
                    idempotent.add("W" + (next + 1) + " migrated twice changes the schema again", path + " ran " + ddl);
                }
                ddl.clear();
            }
        } finally {
            Database.DEFAULT_LISTENER = previous;
        }
        t.check(data.isEmpty(), target + " a random walk through 6 schema versions keeps every row, id and value (" + path + ")"
                + (data.isEmpty() ? "" : " | " + data));
        t.check(idempotent.isEmpty(), target + " migrating the same version twice changes nothing the second time"
                + (idempotent.isEmpty() ? "" : " | " + idempotent));
    }

    private void migrateQuietly(Class<?> model) throws Exception {
        MaliciousInputTest.warnings(() -> {
            Migration.migrate(db, true, true, (Class) model);
            return null;
        });
    }

    // ------------------------------------------------------------------ threads

    private void synchronizedThreads() throws Exception {
        db.tryExecuteVoid("DELETE FROM bf_rows");
        SynchronizedDatabase shared = new SynchronizedDatabase(another());
        AtomicInteger expected = new AtomicInteger();
        Problems problems = new Problems();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        List<Future<?>> work = new ArrayList<>();
        try {
            for (int thread = 0; thread < 16; thread++) {
                final int id = thread;
                work.add(pool.submit(() -> {
                    for (int i = 0; i < 150; i++) {
                        final int n = i;
                        try {
                            if (n % 3 == 0) {
                                try {
                                    shared.executeTransaction(tx -> {
                                        tx.tryExecuteUpdate("INSERT INTO bf_rows (name) VALUES (?)", "t" + id + "-" + n);
                                        tx.tryExecuteUpdate("INSERT INTO bf_rows (name) VALUES (?)", "t" + id + "-" + n + "b");
                                        if (n % 2 == 0) {
                                            throw new IllegalStateException("rolled back on purpose");
                                        }
                                    });
                                    expected.addAndGet(2);
                                } catch (IllegalStateException rolledBack) {
                                    // nothing of this transaction must remain
                                }
                            } else if (n % 3 == 1) {
                                Row row = new Row();
                                row.setDatabase(shared);
                                row.name = "t" + id + "-" + n;
                                row.tryInsert();
                                expected.incrementAndGet();
                            } else {
                                shared.query(Row.class).where("name", "LIKE", "t" + id + "-%").tryGet();
                            }
                        } catch (Throwable error) {
                            synchronized (problems) {
                                problems.add(kind(error), "thread " + id + " op " + n);
                            }
                        }
                    }
                }));
            }
            for (Future<?> future : work) {
                future.get(120, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        long rows = shared.tryExecuteAsJson("SELECT COUNT(*) AS c FROM bf_rows").get(0).getAsJsonObject().get("c").getAsLong();
        shared.tryDisconnect();
        t.check(problems.isEmpty() && rows == expected.get(), target + " 16 threads x 150 inserts, reads and transactions (half rolled back) on one"
                + " SynchronizedDatabase leave exactly the committed rows | expected " + expected.get() + " found " + rows
                + (problems.isEmpty() ? "" : " | " + problems));
    }

    private void poolThreads() throws Exception {
        db.tryExecuteVoid("DELETE FROM bf_rows");
        PoolDatabase pool = new PoolDatabase("brute", 4, poolConfig());
        Problems problems = new Problems();
        ExecutorService threads = Executors.newFixedThreadPool(8);
        List<Future<?>> work = new ArrayList<>();
        try {
            for (int thread = 0; thread < 8; thread++) {
                final int id = thread;
                work.add(threads.submit(() -> {
                    for (int i = 0; i < 150; i++) {
                        try {
                            Row row = new Row();
                            row.setDatabase(pool.getNextDatabase());
                            row.name = "p" + id + "-" + i;
                            row.tryInsert();
                        } catch (Throwable error) {
                            synchronized (problems) {
                                problems.add(kind(error), "thread " + id + " insert " + i);
                            }
                        }
                    }
                }));
            }
            for (Future<?> future : work) {
                future.get(120, TimeUnit.SECONDS);
            }
        } finally {
            threads.shutdownNow();
            for (SynchronizedDatabase connection : pool.getDatabases()) {
                TestKit.quietly(connection::tryDisconnect);
            }
        }
        long rows = db.tryExecuteAsJson("SELECT COUNT(*) AS c FROM bf_rows").get(0).getAsJsonObject().get("c").getAsLong();
        t.check(problems.isEmpty() && rows == 1200, target + " 8 threads x 150 inserts through a PoolDatabase of 4 connections save 1200 rows"
                + " | found " + rows + (problems.isEmpty() ? "" : " | " + problems));
    }

    // ------------------------------------------------------------------ big values

    private void bigValues() throws Exception {
        String big = "x".repeat(5 * 1024 * 1024) + "é😀";
        try {
            Row row = new Row();
            row.setDatabase(db);
            row.name = "big";
            row.body = big;
            row.tryInsert();
            Row back = db.query(Row.class).where("id", row.id).tryFirst();
            t.check(back != null && big.equals(back.body), target + " a 5 MB text value is saved and read back unchanged"
                    + (back == null ? " | not found" : " | length " + (back.body == null ? null : back.body.length())));
        } catch (Throwable error) {
            t.check(false, target + " a 5 MB text value is saved and read back unchanged | " + kind(error));
            recover();
        }
        try {
            db.tryExecuteVoid("DELETE FROM bf_rows");
            long start = System.nanoTime();
            db.executeTransaction(tx -> {
                for (int i = 0; i < 20_000; i++) {
                    tx.tryExecuteUpdate("INSERT INTO bf_rows (name) VALUES (?)", "bulk " + i);
                }
            });
            JsonArray all = db.query(Row.class).getAsJsonArray();
            long seconds = (System.nanoTime() - start) / 1_000_000_000L;
            t.check(all != null && all.size() == 20_000, target + " 20 000 rows inserted in one transaction are all read back as JSON ("
                    + seconds + " s)" + (all == null ? " | null" : " | " + all.size()));
        } catch (Throwable error) {
            t.check(false, target + " 20 000 rows inserted in one transaction are all read back as JSON | " + kind(error));
            recover();
        }
    }
}
