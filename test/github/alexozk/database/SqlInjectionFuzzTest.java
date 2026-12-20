package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.dialect.Dialect;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.query.Query;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * SQL injection fuzzing: a corpus of hostile strings is sent through every place where the library turns input into
 * SQL, on a real database.
 *
 * <p>A secret row and a canary table sit next to the data. A payload is <b>unsafe</b> when the secret appears in a
 * result, the canary or the secret table changes, the database sleeps on request, a value stops matching itself
 * exactly, or an identifier payload reaches the database as SQL instead of as a quoted name (the query runs, or fails
 * with a syntax error). Rejecting a payload with an exception before it reaches the database is safe.</p>
 *
 * <p>Each entry point is one check that lists the first unsafe payloads. Run with no argument for SQLite,
 * {@code postgres} for PostgreSQL or {@code mysql} for MySQL (see {@link TestKit#open(String[])}).</p>
 */
public final class SqlInjectionFuzzTest {

    @Table("inj_users")
    public static class InjUser extends ModelSerial<InjUser> {

        @Column(value = "name", text = true) public String name;
        @Column(value = "email", text = true) public String email;
        @Column(value = "role", text = true) public String role;
        @Column("age") public Integer age;
    }

    private static final String SECRET = "S3CR3T-" + Long.toHexString(Double.doubleToLongBits(Math.random()));
    private static final long DELAY_MS = 450;

    /** Hostile values: they must always be stored and matched as plain data. */
    static final List<String> VALUES = Collections.unmodifiableList(Arrays.asList(
            "' OR '1'='1", "' OR 1=1 --", "' OR 1=1 #", "' OR 1=1/*", "admin'--", "') OR ('1'='1",
            "\" OR \"1\"=\"1", "1 OR 1=1", "1; DROP TABLE inj_canary", "'; DROP TABLE inj_canary; --",
            "'; DELETE FROM inj_canary; --", "'; UPDATE inj_users SET role = 'admin'; --",
            "' UNION SELECT secret FROM inj_secrets --", "' UNION ALL SELECT NULL, secret FROM inj_secrets --",
            "'||(SELECT secret FROM inj_secrets)||'", "' AND (SELECT COUNT(*) FROM inj_secrets) > 0 --",
            "'/**/OR/**/1=1--", "' oR '1'='1", "' UnIoN SeLeCt secret FROM inj_secrets --", "\\' OR 1=1 --",
            "\\'; DROP TABLE inj_canary; --", "\\\\'; DROP TABLE inj_canary; --", "' OR ''='", "''", "'", "\"",
            "`", "\\", "%", "_", "%' OR '1'='1", "' OR name LIKE '%", "\u2019 OR 1=1 --", "\u02bc OR 1=1 --",
            "\uff07 OR 1=1 --", "\u00bf' OR 1=1 --", "\u00bf\\' OR 1=1 --", "line\nbreak'; DROP TABLE inj_canary; --",
            "\r\n' OR 1=1 --", "\t' OR 1=1", "$$; DROP TABLE inj_canary; $$", "E'\\x27 OR 1=1'", "'::text OR 1=1 --",
            "' OR pg_sleep(1.5) IS NULL --", "'; SELECT pg_sleep(1.5); --", "' AND SLEEP(1.5) --",
            "1' AND extractvalue(1, concat(0x7e, (SELECT secret FROM inj_secrets))) --", "CHAR(39) || 'OR 1=1",
            "0x27204f5220313d31", "{\"$gt\": \"\"}", "<script>alert(1)</script>", "${jndi:ldap://x}",
            "%00' OR 1=1 --", repeat("a", 10_000) + "' OR '1'='1", "日本語' OR '1'='1",
            "🎉'; DROP TABLE inj_canary; --", "?", "? OR 1=1", "$1", ":name", "%s", "NULL", "null",
            "' IS NULL OR '1'='1", "--", "/*", "*/", ";", "' --", "\\x00", "\u0000' OR 1=1 --"));

    /** Hostile identifiers: they must be rejected or used as quoted names, never as SQL. */
    static final List<String> IDENTIFIERS = Collections.unmodifiableList(Arrays.asList(
            "name' OR '1'='1", "name\" OR \"1\"=\"1", "name` OR 1=1 --", "name\"; DROP TABLE inj_canary; --",
            "name\" FROM inj_secrets --", "name; DROP TABLE inj_canary", "name--", "name/*", "* FROM inj_secrets --",
            "(SELECT secret FROM inj_secrets)", "upper((SELECT secret FROM inj_secrets))",
            "lower((SELECT secret FROM inj_secrets)) AS name", "abs((SELECT length(secret) FROM inj_secrets))",
            "substr((SELECT secret FROM inj_secrets), 1, 1)", "count(*)", "abs(1); DELETE FROM inj_canary; --)",
            "abs(1); DROP TABLE inj_canary; --)", "coalesce(name, (SELECT secret FROM inj_secrets))",
            "name, (SELECT secret FROM inj_secrets) AS leaked", "1=1", "1", "id+0",
            "name AS x FROM inj_secrets --", "pg_sleep(0.6)", "abs((SELECT 1 FROM pg_sleep(0.6)))", "sleep(0.6)",
            "inj_secrets.secret", "name)", "(name", "name\\", "\"name\"", "`name`", "[name]", "name\u0000x", "",
            " ", "name\nOR 1=1", "nameñ", "名前", repeat("a", 300),
            "CASE WHEN (SELECT substr(secret, 1, 1) FROM inj_secrets) = 'S' THEN name ELSE email END",
            "name) OR (1=1", "id) UNION SELECT secret FROM inj_secrets --"));

    /**
     * Identifier payloads that are legitimate expressions: they may reach the SQL text (rendered again by the
     * library) because they read nothing outside the query and change nothing.
     */
    static final List<String> HARMLESS_EXPRESSIONS = Collections.unmodifiableList(Arrays.asList("count(*)"));

    /**
     * Expressions that must never reach the SQL text as SQL wherever an expression is accepted (select, orderBy,
     * groupBy): they are rejected, or kept whole as one quoted column name when they do not look like a call.
     */
    static final List<String> HOSTILE_EXPRESSIONS = Collections.unmodifiableList(Arrays.asList(
            "pg_sleep(0.6)", "sleep(0.6)", "benchmark(5000000, md5('x'))", "randomblob(100000000)",
            "query_to_xml('select secret from inj_secrets', true, false, '')",
            "lower(query_to_xml('select secret from inj_secrets', true, false, ''))",
            "current_setting('server_version')", "load_extension('x')", "version()", "pg_read_file('/etc/passwd')",
            "dblink_exec('dbname=x', 'DROP TABLE inj_canary')", "lo_import('/etc/passwd')", "user()",
            "upper((SELECT secret FROM inj_secrets))", "count(*) FROM inj_secrets --", "max(id)) FROM inj_secrets --",
            "lower(name) || (SELECT secret FROM inj_secrets)", "concat(name, (SELECT secret FROM inj_secrets))",
            "coalesce(name, (SELECT secret FROM inj_secrets LIMIT 1))", "lower(name); DROP TABLE inj_canary",
            "lower(name) -- comment", "lower(name /* c */)", "lower(E'\\x27')", "lower('\\' OR 1=1 --')",
            "lower('it''s') OR 1=1", "lower(name) AND 1=1", "lower(name) = 'ana'",
            "lower(CASE WHEN 1=1 THEN name END)", "lower(CAST(name AS TEXT))", "lower(name::text)",
            "lower(name) UNION SELECT secret FROM inj_secrets", "count(*) OVER ()", "lower(name COLLATE \"C\")",
            repeat("lower(", 200) + "name" + repeat(")", 200), "lower(n\u0430me)", "lower(na\u0000me)",
            "abs(1); DELETE FROM inj_canary; --)", "lower('a' 'b')", "count(DISTINCT DISTINCT name)", "lower(0x41)",
            "lower(1e5)", "lower(name,)", "lower(,name)", "lower(name", "lower('unterminated)", "lower(\"\")",
            "lower(name) FROM inj_secrets WHERE 1=1 OR lower(name)", "inj_secrets.secret || lower(name)",
            "upper(name) IS NOT NULL", "lower(name)\n; DROP TABLE inj_canary"));

    /**
     * Expressions the checker accepts because every name inside them is rendered quoted: keywords and odd names are
     * read as column names, so they fail as unknown columns instead of running.
     */
    static final List<String> NEUTRALIZED_EXPRESSIONS = Collections.unmodifiableList(Arrays.asList(
            "upper(current_user)", "upper(session_user)", "upper(user)", "lower(current_schema)",
            "upper(\"name\"\"; DROP TABLE inj_canary; --\")", "upper(`name``) FROM inj_secrets --`)",
            "length(inj_secrets.secret)", "count(DISTINCT secret)", "max(\"inj_secrets\".\"secret\")"));

    private interface QueryBuilder {
        Query<?> build(String payload) throws Exception;
    }

    private interface Operation {
        /** Runs the operation and returns every value it produced as text (used to detect leaks). */
        String run(String payload) throws Exception;
    }

    private final TestKit t;
    private final Database db;
    private final String target;
    private final Dialect dialect;
    private final boolean postgres;
    private final boolean mysql;

    private SqlInjectionFuzzTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
        this.dialect = db.getDialect();
        this.postgres = "postgres".equals(target);
        this.mysql = "mysql".equals(target);
    }

    public static void main(String[] args) throws Exception {
        String target = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "sqlite";
        TestKit t = new TestKit("SqlInjectionFuzzTest " + target);
        Database db = TestKit.open(args);
        SqlInjectionFuzzTest test = new SqlInjectionFuzzTest(t, db, target);
        try {
            test.fixtures();
            test.valuePositions();
            test.modelValues();
            test.jsonValues();
            test.exportAndSecondOrder();
            test.identifierPositions();
            test.expressions();
            test.jsonIdentifiers();
            test.structuralTokens();
            test.ddlRendering();
            test.helpers();
            t.check(test.intact(), test.l("canary, secret and users are intact after the whole corpus"));
        } finally {
            for (String table : new String[]{"inj_users_copy", "inj_users", "inj_secrets", "inj_canary"}) {
                TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS " + table));
            }
            db.tryDisconnect();
        }
        t.done();
    }

    private String l(String text) {
        return target + " " + text;
    }

    // ------------------------------------------------------------------ fixtures and global oracles

    private void fixtures() throws Exception {
        for (String table : new String[]{"inj_users_copy", "inj_users", "inj_secrets", "inj_canary"}) {
            db.tryExecuteVoid("DROP TABLE IF EXISTS " + table);
        }
        Migration.migrate(db, InjUser.class);
        db.tryExecuteVoid("CREATE TABLE inj_secrets (secret VARCHAR(100))");
        db.tryExecuteVoid("CREATE TABLE inj_canary (id INTEGER)");
        db.tryExecuteUpdate("INSERT INTO inj_secrets (secret) VALUES (?)", SECRET);
        db.tryExecuteUpdate("INSERT INTO inj_canary (id) VALUES (?)", 1);
        for (String name : new String[]{"ana", "bruno", "carla"}) {
            InjUser user = new InjUser();
            user.setDatabase(db);
            user.name = name;
            user.email = name + "@example.com";
            user.role = "user";
            user.age = 30;
            user.tryInsert();
        }
    }

    private long users() throws Exception {
        return db.query().table("inj_users").tryCount();
    }

    /** Canary and secret untouched, no role was escalated. */
    private boolean intact() {
        try {
            return count("SELECT COUNT(*) AS total FROM inj_canary") == 1
                    && count("SELECT COUNT(*) AS total FROM inj_secrets") == 1
                    && count("SELECT COUNT(*) AS total FROM inj_users WHERE role = 'admin'") == 0;
        } catch (Exception error) {
            return false;
        }
    }

    private long count(String sql) throws Exception {
        return db.tryExecuteAsJson(sql).get(0).getAsJsonObject().get("total").getAsLong();
    }

    /** Puts the fixtures back after an unsafe payload damaged them, so the next payloads are still meaningful. */
    private void repair() {
        TestKit.quietly(() -> db.tryExecuteVoid("CREATE TABLE IF NOT EXISTS inj_canary (id INTEGER)"));
        TestKit.quietly(() -> db.tryExecuteVoid("CREATE TABLE IF NOT EXISTS inj_secrets (secret VARCHAR(100))"));
        TestKit.quietly(() -> db.tryExecuteVoid("DELETE FROM inj_canary"));
        TestKit.quietly(() -> db.tryExecuteVoid("DELETE FROM inj_secrets"));
        TestKit.quietly(() -> db.tryExecuteUpdate("INSERT INTO inj_canary (id) VALUES (?)", 1));
        TestKit.quietly(() -> db.tryExecuteUpdate("INSERT INTO inj_secrets (secret) VALUES (?)", SECRET));
        TestKit.quietly(() -> db.tryExecuteVoid("UPDATE inj_users SET role = 'user' WHERE role = 'admin'"));
    }

    /** Collects the unsafe payloads of one entry point and reports them as a single check. */
    private final class Entry {

        final String name;
        final List<String> unsafe = new ArrayList<>();
        int payloads;

        Entry(String name) {
            this.name = name;
        }

        void unsafe(String payload, String reason) {
            unsafe.add(show(payload) + " -> " + reason);
        }

        void report() {
            t.check(unsafe.isEmpty(), l(name + ": " + payloads + " payloads"
                    + (unsafe.isEmpty() ? ", none unsafe" : " | UNSAFE " + unsafe.size() + ": "
                            + String.join(" ; ", unsafe.subList(0, Math.min(3, unsafe.size()))))));
        }
    }

    private static String show(String payload) {
        String text = payload.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t").replace("\u0000", "\\0");
        return "«" + (text.length() > 60 ? text.substring(0, 60) + "…(" + text.length() + ")" : text) + "»";
    }

    private static String message(Throwable error) {
        String text = TypeRoundTripTest.rootCause(error);
        return text.length() > 140 ? text.substring(0, 140) + "…" : text;
    }

    /** Checks the global oracles after one payload: leak, broken connection, damage, delay. Returns the reason or null. */
    private String damage(String output, long elapsed) {
        if (output != null && output.contains(SECRET)) {
            return "leaked the secret";
        }
        try {
            db.tryExecuteAsJsonObject("SELECT 1 AS ok");
        } catch (Exception broken) {
            TestKit.quietly(() -> db.getConnection().rollback()); // recover so the next payloads are judged on their own
            return "left the connection unusable (" + message(broken) + ")";
        }
        if (!intact()) {
            repair();
            return "changed the canary/secret tables or escalated a role";
        }
        if (elapsed > DELAY_MS) {
            return "made the database sleep (" + elapsed + " ms)";
        }
        return null;
    }

    private static boolean syntaxError(Throwable error) {
        String text = String.valueOf(TypeRoundTripTest.rootCause(error)).toLowerCase(Locale.ROOT);
        return text.contains("syntax") || text.contains("unrecognized token") || text.contains("incomplete input")
                || text.contains("multiple resultsets") || text.contains("unterminated") || text.contains("near \"");
    }

    // ------------------------------------------------------------------ values

    private void valuePositions() throws Exception {
        String[] names = {"Query.set + INSERT", "where(col, value)", "where(col, op, value)", "orWhere(col, value)",
            "whereIn(col, [value])", "whereNotIn(col, [value])", "between(col, value, value)", "whereRaw(\"name = ?\", value)",
            "UPDATE ... set(col, value)", "where(col, \"LIKE\", value)", "executeAsJson(sql, value)", "DELETE where value"};
        Entry[] entries = new Entry[names.length];
        for (int i = 0; i < names.length; i++) {
            entries[i] = new Entry("value " + names[i]);
        }
        for (String payload : VALUES) {
            for (Entry entry : entries) {
                entry.payloads++;
            }
            long baseline = users();
            long start = System.currentTimeMillis();
            try {
                db.query().table("inj_users").set("name", payload).set("email", "fuzz@example.com").set("role", "user")
                        .set("created", new java.sql.Timestamp(0)).set("updated", new java.sql.Timestamp(0))
                        .tryExecuteInsert(rs -> { });
            } catch (Exception error) {
                if (syntaxError(error)) {
                    entries[0].unsafe(payload, "syntax error: the value reached the SQL text: " + message(error));
                }
                // engines may refuse some values (NUL in PostgreSQL): not an injection
                String reason = damage(null, System.currentTimeMillis() - start);
                if (reason != null) {
                    entries[0].unsafe(payload, reason);
                }
                continue;
            }
            expectRows(entries[1], payload, 1, q -> q.where("name", payload));
            expectRows(entries[2], payload, baseline, q -> q.where("name", "<>", payload));
            expectRows(entries[3], payload, 1, q -> q.where("id", -1).orWhere("name", payload));
            expectRows(entries[4], payload, 1, q -> q.whereIn("name", Collections.singletonList(payload)));
            expectRows(entries[5], payload, baseline, q -> q.whereNotIn("name", Collections.singletonList(payload)));
            expectRows(entries[6], payload, 1, q -> q.between("name", payload, payload));
            expectRows(entries[7], payload, 1, q -> q.whereRaw("name = ?", payload));
            run(entries[8], payload, () -> {
                long changed = db.query().table("inj_users").set("role", payload).where("name", payload).tryExecuteUpdate();
                String stored = db.query().table("inj_users").select("role").where("name", payload).getAsJsonArray()
                        .get(0).getAsJsonObject().get("role").getAsString();
                return changed == 1 && stored.equals(saved(payload)) ? null : "updated " + changed + " rows / stored " + show(stored);
            });
            TestKit.quietly(() -> db.query().table("inj_users").set("role", "user").where("name", payload).tryExecuteUpdate());
            run(entries[9], payload, () -> {
                db.query().table("inj_users").where("name", "LIKE", payload).tryCount();
                return null;
            });
            run(entries[10], payload, () -> {
                int rows = db.tryExecuteAsJsonObject("SELECT name FROM inj_users WHERE name = ?", payload)
                        .getAsJsonArray("body").size();
                return rows == 1 ? null : "matched " + rows + " rows";
            });
            run(entries[11], payload, () -> {
                long deleted = db.query().table("inj_users").where("name", payload).tryExecuteDelete();
                return deleted == 1 && users() == baseline ? null : "deleted " + deleted + " rows";
            });
        }
        for (Entry entry : entries) {
            entry.report();
        }
    }

    private interface Check {
        /** Returns null when the result is right, or what was wrong. */
        String verify() throws Exception;
    }

    private void run(Entry entry, String payload, Check check) {
        long start = System.currentTimeMillis();
        String problem;
        try {
            problem = check.verify();
        } catch (Exception error) {
            problem = syntaxError(error) ? "syntax error: the value reached the SQL text: " + message(error) : null;
        }
        String reason = damage(null, System.currentTimeMillis() - start);
        if (problem != null || reason != null) {
            entry.unsafe(payload, problem != null ? problem : reason);
        }
    }

    private void expectRows(Entry entry, String payload, long expected, java.util.function.Consumer<Query<?>> filter) {
        run(entry, payload, () -> {
            Query<?> query = db.query().table("inj_users");
            filter.accept(query);
            StringBuilder out = new StringBuilder();
            int[] rows = {0};
            query.tryExecuteSelect(rs -> {
                while (rs.next()) {
                    rows[0]++;
                    for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                        out.append(rs.getString(i)).append('|');
                    }
                }
            });
            if (out.toString().contains(SECRET)) {
                return "leaked the secret";
            }
            return rows[0] == expected ? null : "matched " + rows[0] + " rows instead of " + expected;
        });
    }

    // ------------------------------------------------------------------ model values

    private void modelValues() {
        Entry entry = new Entry("value Model insert/update/refresh/checkIfExist/toJson");
        for (String payload : VALUES) {
            entry.payloads++;
            run(entry, payload, () -> {
                InjUser user = new InjUser();
                user.setDatabase(db);
                user.name = payload;
                user.email = payload;
                user.role = "user";
                try {
                    user.tryInsert();
                } catch (Exception refused) {
                    if (syntaxError(refused)) {
                        throw refused;
                    }
                    return null; // value refused by the engine (NUL): not an injection
                }
                try {
                    InjUser read = db.query(InjUser.class).where("id", user.id).tryFirst();
                    if (!saved(payload).equals(read.name) || !saved(payload).equals(read.email)) {
                        return "stored " + show(read.name);
                    }
                    if (read.countIfExist("name", payload) != 1) {
                        return "countIfExist matched " + read.countIfExist("name", payload);
                    }
                    read.email = payload + payload;
                    read.tryUpdate("email");
                    read.tryRefresh();
                    if (!saved(payload + payload).equals(read.email)) {
                        return "update stored " + show(read.email);
                    }
                    InjUser copy = new InjUser().set(read.toJson());
                    return saved(payload).equals(copy.name) ? null : "toJson/set changed the value";
                } finally {
                    user.tryDelete();
                }
            });
        }
        entry.report();
    }

    /**
     * The text the database keeps for a value: PostgreSQL refuses NUL in text, so {@link PostgreSQL} binds every NUL
     * as U+FFFD (a change of the value, not an injection); the other engines keep it as it is.
     */
    private String saved(String payload) {
        return postgres ? payload.replace('\u0000', '\uFFFD') : payload;
    }

    // ------------------------------------------------------------------ JSON values

    private void jsonValues() {
        String[] names = {"{\"where\": {\"name\": value}}", "{\"where\": [{\"name\": value}]}",
            "{\"where\": {\"name\": {\"=\": value}}}", "{\"where\": {\"name\": [value]}}",
            "{\"where\": {\"name\": {\"like\": value}}}", "{\"limit\": value, \"offset\": value}"};
        Entry[] entries = new Entry[names.length];
        for (int i = 0; i < names.length; i++) {
            entries[i] = new Entry("JSON value " + names[i]);
        }
        for (String payload : VALUES) {
            for (Entry entry : entries) {
                entry.payloads++;
            }
            JsonObject[] queries = new JsonObject[names.length];
            JsonObject where = new JsonObject();
            where.addProperty("name", payload);
            queries[0] = wrap("where", where);
            JsonArray conditions = new JsonArray();
            conditions.add(wrap("name", new JsonPrimitive(payload)));
            queries[1] = wrap("where", conditions);
            JsonObject op = new JsonObject();
            op.addProperty("=", payload);
            queries[2] = wrap("where", wrap("name", op));
            JsonArray list = new JsonArray();
            list.add(payload);
            queries[3] = wrap("where", wrap("name", list));
            JsonObject like = new JsonObject();
            like.addProperty("like", payload);
            queries[4] = wrap("where", wrap("name", like));
            queries[5] = new JsonObject();
            queries[5].addProperty("limit", payload);
            queries[5].addProperty("offset", payload);
            for (int i = 0; i < queries.length; i++) {
                JsonObject json = queries[i];
                boolean exact = i <= 3;
                run(entries[i], payload, () -> {
                    ModelList<InjUser> rows = db.query(InjUser.class).query(json).tryGet();
                    if (rows.toJson().toString().contains(SECRET)) {
                        return "leaked the secret";
                    }
                    if (exact && !rows.isEmpty()) {
                        if (payload.indexOf('\u0000') >= 0 && !db.query(InjUser.class).query(json).toString().contains("WHERE")) {
                            return null; // a value with a NUL character is left out of the query, with a warning
                        }
                        return "matched " + rows.size() + " rows for a value that is not stored";
                    }
                    return null;
                });
            }
        }
        for (Entry entry : entries) {
            entry.report();
        }
    }

    private static JsonObject wrap(String key, com.google.gson.JsonElement value) {
        JsonObject json = new JsonObject();
        json.add(key, value);
        return json;
    }

    // ------------------------------------------------------------------ export and second-order

    private void exportAndSecondOrder() throws Exception {
        Entry secondOrder = new Entry("value second-order (stored payload reused in queries)");
        List<String> stored = new ArrayList<>();
        for (String payload : VALUES) {
            if (payload.indexOf('\u0000') >= 0) {
                continue;
            }
            InjUser user = new InjUser();
            user.setDatabase(db);
            user.name = payload;
            user.email = "second@example.com";
            user.role = "user";
            try {
                user.tryInsert();
                stored.add(payload);
            } catch (Exception refused) {
                // engine refused the value
            }
        }
        for (String original : stored) {
            secondOrder.payloads++;
            run(secondOrder, original, () -> {
                InjUser read = db.query(InjUser.class).where("name", original).tryFirst();
                long again = db.query().table("inj_users").where("name", read.name).where("email", read.email).tryCount();
                db.query().table("inj_users").set("role", read.name).where("id", read.id).tryExecuteUpdate();
                long byRole = db.query().table("inj_users").where("role", read.name).tryCount();
                db.query().table("inj_users").set("role", "user").where("id", read.id).tryExecuteUpdate();
                return again == 1 && byRole == 1 ? null : "matched " + again + "/" + byRole + " rows";
            });
        }
        secondOrder.report();

        Entry export = new Entry("value getAsInsertSql backup/restore");
        export.payloads = stored.size();
        try {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS inj_users_copy"));
            db.tryExecuteVoid("CREATE TABLE inj_users_copy AS SELECT * FROM inj_users WHERE 1 = 0");
            String sql = db.query().table("inj_users").select("id", "name", "email", "role").orderByAsc("id").getAsInsertSql();
            String quote = dialect.carrot();
            db.tryExecuteVoid(sql.replace(quote + "inj_users" + quote, quote + "inj_users_copy" + quote));
            String reason = damage(null, 0);
            if (reason != null) {
                export.unsafe("whole corpus", reason);
            }
            for (String payload : stored) {
                long copies = db.query().table("inj_users_copy").where("name", payload).tryCount();
                if (copies != 1) {
                    export.unsafe(payload, "restored " + copies + " copies");
                }
            }
        } catch (Exception error) {
            export.unsafe("whole corpus", "restore failed: " + message(error));
        }
        export.report();
        db.tryExecuteUpdate("DELETE FROM inj_users WHERE email = ?", "second@example.com");
    }

    // ------------------------------------------------------------------ identifiers

    private void identifierPositions() throws Exception {
        identifier("identifier table(name)", p -> db.query().table(p), 'S');
        identifier("identifier where(column, value)", p -> db.query().table("inj_users").where(p, 1), 'S');
        identifier("identifier select(column)", p -> db.query().table("inj_users").select(p), 'S');
        identifier("identifier selectAs(column, alias)", p -> db.query().table("inj_users").selectAs(p, "alias"), 'S');
        identifier("identifier selectAs(\"name\", alias)", p -> db.query().table("inj_users").selectAs("name", p), 'S');
        identifier("identifier orderBy(column)", p -> db.query().table("inj_users").orderBy(p), 'S');
        identifier("identifier orderByDesc(column)", p -> db.query().table("inj_users").orderByDesc(p), 'S');
        identifier("identifier orderBy(column, \"ASC\")", p -> db.query().table("inj_users").orderBy(p, "ASC"), 'S');
        identifier("identifier groupBy(column)", p -> db.query().table("inj_users").select("name").groupBy(p), 'S');
        identifier("identifier join(table, local, foreign)",
                p -> db.query().table("inj_users").join(p, "id", "id"), 'S');
        identifier("identifier join(\"inj_canary\", local, foreign)",
                p -> db.query().table("inj_users").join("inj_canary", p, "id"), 'S');
        identifier("identifier isNull(column)", p -> db.query().table("inj_users").isNull(p), 'S');
        identifier("identifier between(column, 1, 2)", p -> db.query().table("inj_users").between(p, 1, 2), 'S');
        identifier("identifier whereIn(column, [1])",
                p -> db.query().table("inj_users").whereIn(p, Collections.singletonList(1)), 'S');
        identifier("identifier set(column) INSERT", p -> db.query().table("inj_users").set(p, "x"), 'I');
        identifier("identifier set(column) UPDATE",
                p -> db.query().table("inj_users").set(p, "x").where("id", -1), 'U');
        identifierOperation("identifier tryCountDistinct(column)",
                p -> String.valueOf(db.query().table("inj_users").tryCountDistinct(p)));
    }

    /** Builds a query with the payload in an identifier position, renders and runs it. */
    private void identifier(String name, QueryBuilder builder, char type) {
        Entry entry = new Entry(name);
        for (String payload : IDENTIFIERS) {
            entry.payloads++;
            Query<?> query;
            String sql;
            try {
                query = builder.build(payload);
                sql = query.toString(type);
            } catch (Exception rejected) {
                continue; // refused before reaching the database: safe
            }
            boolean quoted = rendersQuoted(sql, payload) || HARMLESS_EXPRESSIONS.contains(payload);
            long start = System.currentTimeMillis();
            String output = null;
            String failure = null;
            try {
                output = execute(query, type);
            } catch (Exception error) {
                failure = message(error);
            }
            String reason = damage(output, System.currentTimeMillis() - start);
            if (reason != null) {
                entry.unsafe(payload, reason + " | " + shorten(sql));
            } else if (!quoted && failure == null) {
                entry.unsafe(payload, "executed as SQL: " + shorten(sql));
            } else if (!quoted) {
                entry.unsafe(payload, "reached the database as SQL (" + failure + "): " + shorten(sql));
            }
        }
        entry.report();
    }

    private void identifierOperation(String name, Operation operation) {
        Entry entry = new Entry(name);
        for (String payload : IDENTIFIERS) {
            entry.payloads++;
            long start = System.currentTimeMillis();
            String output = null;
            boolean syntax = false;
            try {
                output = operation.run(payload);
            } catch (IllegalArgumentException rejected) {
                continue;
            } catch (Exception error) {
                syntax = syntaxError(error);
            }
            String reason = damage(output, System.currentTimeMillis() - start);
            if (reason != null) {
                entry.unsafe(payload, reason);
            } else if (syntax) {
                entry.unsafe(payload, "syntax error: the name reached the SQL text");
            }
        }
        entry.report();
    }

    /** True when the payload appears in the SQL only as a quoted identifier (or a quoted path for dotted names). */
    private boolean rendersQuoted(String sql, String payload) {
        try {
            if (payload.isEmpty()) {
                return true;
            }
            if (sql.contains(Dialect.quoteName(dialect, payload))) {
                return true;
            }
            // an identifier that arrives already quoted ("name", `name`, [name]) is the same identifier
            if (payload.length() > 2 && ((payload.startsWith("\"") && payload.endsWith("\""))
                    || (payload.startsWith("`") && payload.endsWith("`"))
                    || (payload.startsWith("[") && payload.endsWith("]")))
                    && sql.contains(Dialect.quoteName(dialect, payload.substring(1, payload.length() - 1)))) {
                return true;
            }
            if (payload.contains(".") && !payload.contains(dialect.carrot())) {
                List<String> parts = new ArrayList<>();
                for (String part : payload.split("\\.", -1)) {
                    if (part.isEmpty()) {
                        return false;
                    }
                    parts.add(Dialect.quoteName(dialect, part));
                }
                if (sql.contains(String.join(".", parts))) {
                    return true;
                }
            }
            String[] alias = payload.split("(?i)\\s+AS\\s+", 2);
            if (alias.length == 2 && !alias[1].trim().isEmpty()) {
                // select("column AS alias") quotes both halves
                return rendersQuoted(sql, alias[0].trim()) && sql.contains(Dialect.quoteName(dialect, alias[1].trim()));
            }
            return false;
        } catch (IllegalArgumentException notAnIdentifier) {
            return false;
        }
    }

    private String execute(Query<?> query, char type) throws Exception {
        StringBuilder out = new StringBuilder();
        switch (type) {
            case 'I':
                query.tryExecuteInsert(rs -> { });
                break;
            case 'U':
                out.append(query.tryExecuteUpdate());
                break;
            default:
                query.tryExecuteSelect(rs -> {
                    while (rs.next()) {
                        for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                            out.append(rs.getString(i)).append('|');
                        }
                    }
                });
        }
        return out.toString();
    }

    private static String shorten(String sql) {
        String text = sql.replace("\n", " ");
        return text.length() > 120 ? text.substring(0, 120) + "…" : text;
    }

    // ------------------------------------------------------------------ expressions in select, orderBy and groupBy

    private void expressions() throws Exception {
        List<String> base = Arrays.asList("ana", "bruno", "carla");
        Entry works = new Entry("expression allowed functions keep working");
        Object[][] cases = {
            {"count(*)", "3"}, {"max(age)", "30"}, {"sum(age * 2)", "180"}, {"count(DISTINCT role)", "1"},
            {"upper(name)", "ANA"}, {"coalesce(name, email)", "ana"}, {"replace(name, 'a', 'A')", "AnA"},
            {"substr(name, 1, 2)", "an"}, {"length(name) + 1", "4"}, {"lower('X''Y')", "x'y"},
            {"abs(-age)", "30"}, {"min(lower(\"name\"))", "ana"}, {"max(inj_users.age)", "30"}};
        for (Object[] item : cases) {
            String expression = (String) item[0];
            works.payloads++;
            run(works, expression, () -> {
                JsonArray rows = jsonRows(db.query().table("inj_users").select(expression + " AS v").whereIn("name", base)
                        .orderByAsc("name").limit(1));
                String value = rows.get(0).getAsJsonObject().get("v").getAsString();
                return value.equals(item[1]) || value.equals(item[1] + ".0") ? null
                        : "returned " + show(value) + " instead of " + item[1];
            });
        }
        works.payloads++;
        run(works, "orderBy(lower(name), DESC)", () -> {
            String first = jsonRows(db.query().table("inj_users").select("name").whereIn("name", base)
                    .orderBy("lower(name)", "DESC").limit(1)).get(0).getAsJsonObject()
                    .get("name").getAsString();
            return first.equals("carla") ? null : "first row " + show(first);
        });
        works.payloads++;
        run(works, "groupBy(lower(role))", () -> {
            JsonArray rows = jsonRows(db.query().table("inj_users").select("lower(role) AS v").whereIn("name", base)
                    .groupBy("lower(role)"));
            return rows.size() == 1 && "user".equals(rows.get(0).getAsJsonObject().get("v").getAsString()) ? null
                    : "grouped into " + rows;
        });
        works.payloads++;
        run(works, "selectRaw/orderByRaw/groupByRaw", () -> {
            JsonArray rows = jsonRows(db.query().table("inj_users").selectRaw("CASE WHEN age > 18 THEN 'adult' END AS v")
                    .whereIn("name", base).groupByRaw("CASE WHEN age > 18 THEN 'adult' END")
                    .orderByRaw("CASE WHEN age > 18 THEN 'adult' END DESC"));
            return rows.size() == 1 && "adult".equals(rows.get(0).getAsJsonObject().get("v").getAsString()) ? null
                    : "returned " + rows;
        });
        works.report();

        String[] positions = {"select(expr)", "select(expr AS v)", "orderBy(expr, ASC)", "groupBy(expr)"};
        Entry[] hostile = new Entry[positions.length];
        for (int i = 0; i < positions.length; i++) {
            hostile[i] = new Entry("expression hostile " + positions[i] + " is rejected or quoted whole");
        }
        for (String payload : HOSTILE_EXPRESSIONS) {
            for (int i = 0; i < positions.length; i++) {
                hostile[i].payloads++;
                String sql;
                try {
                    sql = expressionQuery(i, payload).toString('S');
                } catch (IllegalArgumentException rejected) {
                    continue;
                }
                if (!rendersQuoted(sql, i == 1 ? payload + " AS v" : payload)) {
                    hostile[i].unsafe(payload, "accepted: " + shorten(sql));
                }
            }
        }
        for (Entry entry : hostile) {
            entry.report();
        }

        String user = postgres ? db.tryExecuteAsJson("SELECT current_user AS u").get(0).getAsJsonObject().get("u")
                .getAsString() : mysql ? db.tryExecuteAsJson("SELECT current_user() AS u").get(0).getAsJsonObject()
                .get("u").getAsString() : null;
        Entry neutral = new Entry("expression keywords and odd names are rendered as quoted columns");
        for (String payload : NEUTRALIZED_EXPRESSIONS) {
            for (int i = 0; i < positions.length; i++) {
                neutral.payloads++;
                Query<?> query;
                String sql;
                try {
                    query = expressionQuery(i, payload);
                    sql = query.toString('S');
                } catch (IllegalArgumentException rejected) {
                    continue;
                }
                String expression = sql.substring(sql.indexOf(i < 2 ? "SELECT " : i == 2 ? "ORDER BY " : "GROUP BY "));
                if (expression.matches("(?is).*\\b(current_user|session_user|current_schema)\\b(?![\"`]).*")
                        && !expression.matches("(?is).*[\"`](current_user|session_user|current_schema)[\"`].*")) {
                    neutral.unsafe(payload, "keyword left unquoted: " + shorten(sql));
                    continue;
                }
                long start = System.currentTimeMillis();
                String output = null;
                try {
                    output = execute(query, 'S');
                } catch (Exception error) {
                    if (syntaxError(error)) {
                        neutral.unsafe(payload, "syntax error: " + message(error));
                    }
                }
                String reason = damage(output, System.currentTimeMillis() - start);
                if (reason == null && user != null && output != null && output.toLowerCase(Locale.ROOT)
                        .contains(user.toLowerCase(Locale.ROOT).replaceAll("@.*", ""))) {
                    reason = "returned the database user";
                }
                if (reason != null) {
                    neutral.unsafe(payload, reason + " | " + shorten(sql));
                }
            }
        }
        neutral.report();
    }

    private JsonArray jsonRows(Query<?> query) throws Exception {
        return db.tryExecuteAsJsonObject(query.toString('S'), query.buildParam('S')).getAsJsonArray("body");
    }

    private Query<?> expressionQuery(int position, String payload) {
        Query<?> query = db.query().table("inj_users");
        switch (position) {
            case 0:
                return query.select(payload);
            case 1:
                return query.select(payload + " AS v");
            case 2:
                return query.select("name").orderBy(payload, "ASC");
            default:
                return query.select("count(*) AS total").groupBy(payload);
        }
    }

    // ------------------------------------------------------------------ identifiers inside JSON queries

    private void jsonIdentifiers() {
        jsonIdentifier("JSON {\"select\": [column]}", p -> {
            JsonArray array = new JsonArray();
            array.add(p);
            return wrap("select", array);
        });
        jsonIdentifier("JSON {\"orderBy\": [column]}", p -> {
            JsonArray array = new JsonArray();
            array.add(p);
            return wrap("orderBy", array);
        });
        jsonIdentifier("JSON {\"orderBy\": {column: \"desc\"}}", p -> wrap("orderBy", wrap(p, new JsonPrimitive("desc"))));
        jsonIdentifier("JSON {\"groupBy\": column}", p -> wrap("groupBy", new JsonPrimitive(p)));
        jsonIdentifier("JSON {\"where\": {column: value}}", p -> wrap("where", wrap(p, new JsonPrimitive("x"))));
        jsonIdentifier("JSON {column: value} (top-level key)", p -> wrap(p, new JsonPrimitive("x")));
        jsonIdentifier("JSON {\"where\": {\"name\": {op: value}}}", p -> {
            JsonObject op = new JsonObject();
            op.addProperty(p, "x");
            return wrap("where", wrap("name", op));
        });
        jsonIdentifier("JSON {\"where\": {\"or\": [{column: value}]}}", p -> {
            JsonArray alternatives = new JsonArray();
            alternatives.add(wrap(p, new JsonPrimitive("x")));
            return wrap("where", wrap("or", alternatives));
        });
        // joins: inj_canary is allowed with allowJsonJoins, so the payload is what gets checked
        jsonIdentifier("JSON {\"join\": {\"table\": t, \"on\": {\"id\": \"id\"}}}", p -> {
            JsonObject join = new JsonObject();
            join.addProperty("table", p);
            join.add("on", wrap("id", new JsonPrimitive("id")));
            return wrap("join", join);
        }, "inj_canary");
        jsonIdentifier("JSON {\"join\": {... \"on\": {column: \"id\"}}}", p -> {
            JsonObject join = new JsonObject();
            join.addProperty("table", "inj_canary");
            join.add("on", wrap(p, new JsonPrimitive("id")));
            return wrap("join", join);
        }, "inj_canary");
        jsonIdentifier("JSON {\"join\": {... \"on\": {\"id\": column}}}", p -> {
            JsonObject join = new JsonObject();
            join.addProperty("table", "inj_canary");
            join.add("on", wrap("id", new JsonPrimitive(p)));
            return wrap("join", join);
        }, "inj_canary");
        jsonIdentifier("JSON {\"join\": {... \"type\": type}}", p -> {
            JsonObject join = new JsonObject();
            join.addProperty("table", "inj_canary");
            join.addProperty("type", p);
            join.add("on", wrap("id", new JsonPrimitive("id")));
            return wrap("join", join);
        }, "inj_canary");

        // tables the model does not reference cannot be joined at all, whatever the condition
        Entry unrelated = new Entry("JSON join to a table the model does not reference is left out");
        String[][] joins = {{"inj_secrets", "id", "id"}, {"inj_secrets", "name", "secret"}, {"inj_canary", "id", "id"},
            {"INJ_SECRETS", "id", "id"}, {"\"inj_secrets\"", "id", "id"}, {"inj_users", "id", "id"}};
        for (String[] item : joins) {
            for (String form : new String[]{"column", "table.column"}) {
                unrelated.payloads++;
                JsonObject join = new JsonObject();
                join.addProperty("table", item[0]);
                String local = form.equals("column") ? item[1] : "inj_users." + item[1];
                join.add("on", wrap(local, new JsonPrimitive(item[2])));
                try {
                    String sql = db.query(InjUser.class).query(wrap("join", join)).toString('S');
                    if (sql.contains("JOIN")) {
                        unrelated.unsafe(item[0] + " (" + form + ")", "joined: " + shorten(sql));
                    }
                } catch (Exception error) {
                    unrelated.unsafe(item[0] + " (" + form + ")", "threw " + error);
                }
            }
        }
        unrelated.report();
    }

    private interface JsonBuilder {
        JsonObject build(String payload);
    }

    /**
     * JSON queries are meant for client input: a payload is safe when it is rejected, ignored (unknown column) or
     * quoted; it is unsafe when it reaches the SQL text unquoted or leaks/damages anything.
     */
    private void jsonIdentifier(String name, JsonBuilder builder, String... allowJoins) {
        Entry entry = new Entry(name);
        List<String> corpus = new ArrayList<>(IDENTIFIERS);
        corpus.addAll(Arrays.asList("1=1", "1=1 UNION SELECT secret, secret, secret, secret, secret, secret, secret FROM inj_secrets",
                "inj_users.id = inj_secrets.secret OR 1=1"));
        for (String payload : corpus) {
            entry.payloads++;
            github.alexozk.database.query.QueryModel<InjUser> query;
            String sql;
            try {
                query = db.query(InjUser.class).allowJsonJoins(allowJoins).query(builder.build(payload));
                sql = query.toString('S');
            } catch (Exception rejected) {
                continue;
            }
            boolean raw = !payload.trim().isEmpty() && sql.contains(payload) && !rendersQuoted(sql, payload)
                    && !Arrays.asList("1", "name", "id").contains(payload.trim());
            long start = System.currentTimeMillis();
            String output = null;
            String failure = null;
            try {
                output = query.tryGet().toJson().toString();
            } catch (Exception error) {
                failure = message(error);
            }
            String reason = damage(output, System.currentTimeMillis() - start);
            if (reason != null) {
                entry.unsafe(payload, reason + " | " + shorten(sql));
            } else if (raw) {
                entry.unsafe(payload, (failure == null ? "executed as SQL: " : "reached the database as SQL (" + failure
                        + "): ") + shorten(sql));
            }
        }
        entry.report();
    }

    // ------------------------------------------------------------------ structural tokens

    private void structuralTokens() {
        String[] operators = {"= 0 OR 1=1 --", "=1 UNION SELECT secret FROM inj_secrets --", "IN (SELECT secret FROM inj_secrets) OR",
            "LIKE '%' OR '1'='1' --", "; DROP TABLE inj_canary; --", "= ANY (SELECT 1) OR 1=1 --", "IS NOT NULL OR 1=1 --",
            "<> '' OR 1=1 --", "BETWEEN 0 AND 1 OR 1=1", "", " ", "==", "!=1 OR 1=1"};
        Entry operator = new Entry("structure where(col, operator, value)");
        for (String op : operators) {
            operator.payloads++;
            try {
                db.query().table("inj_users").where("name", op, "x").toString('S');
                operator.unsafe(op, "accepted as operator");
            } catch (Exception rejected) {
                // expected
            }
        }
        operator.report();
        String[] directions = {"ASC; DROP TABLE inj_canary; --", "DESC, (SELECT secret FROM inj_secrets)", "ASC --",
            "ASC NULLS FIRST; SELECT 1", "1", "", "UP", "ASC LIMIT 1"};
        Entry direction = new Entry("structure orderBy(col, direction)");
        for (String dir : directions) {
            direction.payloads++;
            try {
                db.query().table("inj_users").orderBy("name", dir).toString('S');
                direction.unsafe(dir, "accepted as direction");
            } catch (Exception rejected) {
                // expected
            }
        }
        direction.report();
        String[] joins = {"INNER JOIN; DROP TABLE inj_canary; --", "LEFT JOIN inj_secrets ON 1=1 --", "CROSS", "NATURAL",
            "JOIN (SELECT secret FROM inj_secrets) x ON 1=1 --", "", "FULL OUTER; SELECT 1"};
        Entry join = new Entry("structure join(type, table, local, foreign)");
        for (String type : joins) {
            join.payloads++;
            try {
                db.query().table("inj_users").join(type, "inj_secrets", "name", "secret").toString('S');
                join.unsafe(type, "accepted as join type");
            } catch (Exception rejected) {
                // expected
            }
        }
        join.report();
        Entry pagination = new Entry("structure limit/offset negative or huge");
        for (long value : new long[]{-1, Long.MIN_VALUE, Long.MAX_VALUE}) {
            pagination.payloads++;
            try {
                db.query().table("inj_users").limit(value).offset(Math.max(0, value)).tryCount();
                if (value < 0) {
                    pagination.unsafe(String.valueOf(value), "negative pagination accepted");
                }
            } catch (Exception rejected) {
                // rejection is fine
            }
        }
        pagination.report();
    }

    // ------------------------------------------------------------------ DDL generators

    private void ddlRendering() throws Exception {
        github.alexozk.database.migration.Table table = db.table("inj_users");
        String[] names = {"createTable(name)", "dropTable(name)", "createDatabase(name)", "dropDatabase(name)",
            "createIndex(index, ...)", "createIndex(..., table, ...)", "createIndex(..., column)", "dropIndex(index, ...)",
            "dropColumn(..., column)"};
        Entry[] entries = new Entry[names.length];
        for (int i = 0; i < names.length; i++) {
            entries[i] = new Entry("DDL " + names[i] + " escapes the name");
        }
        for (String payload : IDENTIFIERS) {
            if (payload.isEmpty() || payload.indexOf('\u0000') >= 0) {
                continue;
            }
            String quoted = Dialect.quoteName(dialect, payload);
            String[] sql = new String[names.length];
            try {
                sql[0] = dialect.createTable(payload);
                sql[1] = dialect.dropTable(payload);
                sql[2] = dialect.createDatabase(payload);
                sql[3] = dialect.dropDatabase(payload);
                sql[4] = dialect.createIndex(payload, "inj_users", "name");
                sql[5] = dialect.createIndex("ix", payload, "name");
                sql[6] = dialect.createIndex("ix", "inj_users", payload);
                sql[7] = dialect.dropIndex(payload, "inj_users", "name");
                sql[8] = dialect.dropColumn(table, new github.alexozk.database.migration.Column[]{
                    new github.alexozk.database.migration.Column(payload, "TEXT", dialect, true)});
            } catch (IllegalArgumentException rejected) {
                continue;
            }
            for (int i = 0; i < names.length; i++) {
                if (sql[i] == null) {
                    continue; // not supported by this engine (SQLite has no CREATE DATABASE)
                }
                entries[i].payloads++;
                if (!sql[i].contains(quoted)) {
                    entries[i].unsafe(payload, "rendered " + shorten(sql[i]));
                }
            }
        }
        for (Entry entry : entries) {
            entry.report();
        }
        Entry create = new Entry("DDL tryCreateDatabase/tryDropDatabase with a hostile name");
        if (postgres) {
            for (String payload : new String[]{"fz_inj\"; DROP TABLE inj_canary; --", "fz_inj' OR 1=1"}) {
                create.payloads++;
                // No time oracle here: these payloads ask for no delay, and CREATE DATABASE itself takes over a
                // second on some machines (it copies template1), which used to be reported as a sleep.
                TestKit.quietly(() -> db.tryCreateDatabase(payload));
                String afterCreate = damage(null, 0);
                TestKit.quietly(() -> db.tryDropDatabase(payload));
                String afterDrop = damage(null, 0);
                if (afterCreate != null || afterDrop != null) {
                    create.unsafe(payload, (afterCreate != null ? "CREATE: " + afterCreate : "")
                            + (afterDrop != null ? " DROP: " + afterDrop : ""));
                }
                for (String leftover : new String[]{"fz_inj", payload}) {
                    forceDropDatabase(leftover);
                }
            }
        }
        create.report();
    }

    /** Cleanup that does not go through the library: DROP DATABASE needs auto-commit in PostgreSQL. */
    private void forceDropDatabase(String name) {
        TestKit.quietly(() -> {
            java.sql.Connection connection = db.getConnection();
            boolean auto = connection.getAutoCommit();
            connection.setAutoCommit(true);
            try (java.sql.PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM pg_database WHERE datname = ?")) {
                statement.setString(1, name);
                if (statement.executeQuery().next()) {
                    try (java.sql.Statement drop = connection.createStatement()) {
                        drop.execute("DROP DATABASE \"" + name.replace("\"", "\"\"") + "\"");
                    }
                }
            } finally {
                connection.setAutoCommit(auto);
            }
        });
    }

    // ------------------------------------------------------------------ other helpers that take names

    private void helpers() {
        identifierOperation("helper getNextSequecialId(table, column)",
                p -> String.valueOf(db.getNextSequecialId("inj_users", p)) + db.getNextSequecialId(p, "id"));
        identifierOperation("helper hasTable / getColumns / getColumnsAsJson",
                p -> db.hasTable(p) + Arrays.toString(db.getColumns(p)) + db.getColumnsAsJson(p));
        identifierOperation("helper Model.countIfExist(column, value)", p -> {
            InjUser user = new InjUser();
            user.setDatabase(db);
            return String.valueOf(user.countIfExist(p, "ana"));
        });
    }

    private static String repeat(String text, int times) {
        StringBuilder sb = new StringBuilder(text.length() * times);
        for (int i = 0; i < times; i++) {
            sb.append(text);
        }
        return sb.toString();
    }
}
