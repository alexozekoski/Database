package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.query.QueryModel;
import java.io.File;
import java.io.OutputStream;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Security audit of the parts of the library that turn input into SQL text, written from current attack classes:
 *
 * <ul>
 * <li><b>Checked expressions</b> ({@code select}, {@code orderBy}, {@code groupBy}): whatever the checker accepts must
 * be rendered without a comment or statement separator outside quotes (property test over generated expressions),
 * and must keep its meaning when executed.</li>
 * <li><b>JDBC URL building</b>: host and database names are written into the JDBC URL; characters such as
 * {@code ?}, {@code &} and {@code /} in them must not add or change driver properties (the "JDBC URL injection"
 * class behind CVE-2023-32697, CVE-2025-24787, CVE-2025-13268 and several OpenRefine advisories). Credentials must
 * not be written into the URL. The URL is captured before connecting and parsed with each driver's own parser, so
 * no server is needed for these checks.</li>
 * <li><b>Exported SQL</b> ({@code getAsInsertSql}): the script must load back exactly the exported values, including
 * quotes, backslashes and line breaks, also when PostgreSQL runs with {@code standard_conforming_strings = off}, and
 * for special values such as {@code NaN}.</li>
 * <li><b>Model queries</b>: JSON filters from clients combined with filters set by the application must never widen
 * the application's filter (differential test against an in-memory evaluation over random condition trees),
 * columns that are not selectable must stay out of reach whatever their spelling, an empty {@code IN} list must not
 * match everything, and update/delete of a model without a primary key value must touch no row. Reserved words as
 * column names must work through the whole model path.</li>
 * <li><b>Drivers</b>: the bundled driver versions must be outside the ranges of their published CVEs.</li>
 * </ul>
 *
 * <p>Arguments: none for SQLite, {@code postgres} or {@code mysql} as in {@link TestKit#open(String[])}. Random parts use
 * the seed in {@code -Dtests.security.seed} (default 20261218).</p>
 */
public final class SecurityAuditTest {

    // ------------------------------------------------------------------ models

    /** A document of a tenant, with a column clients may not see. */
    @Table("sa_docs")
    public static class Doc extends ModelSerial<Doc> {
        @Column("tenant")
        public Integer tenant;
        @Column("title")
        public String title;
        @Column(value = "secret", select = false)
        public String secret;

        public Doc() {
        }

        public Doc(Database database) {
            super(database);
        }
    }

    /** Columns named after SQL reserved words, and one with upper case letters. */
    @Table("sa_reserved")
    public static class Reserved extends ModelSerial<Reserved> {
        @Column("order")
        public Integer order;
        @Column("group")
        public String group;
        @Column("select")
        public String select;
        @Column("user")
        public String user;
        @Column("from")
        public String from;
        @Column("limit")
        public Integer limit;
        @Column("CamelCase")
        public String camel;

        public Reserved() {
        }

        public Reserved(Database database) {
            super(database);
        }
    }

    /** Owners of documents, with a token clients may not see. */
    @Table("sa_owners")
    public static class Owner extends ModelSerial<Owner> {
        @Column("name")
        public String name;
        @Column(value = "token", select = false)
        public String token;

        public Owner() {
        }

        public Owner(Database database) {
            super(database);
        }
    }

    /** A model with a natural (text) primary key. */
    @Table("sa_settings")
    public static class Setting extends Model<Setting> {
        @Column(value = "setting_key", primary = true)
        public String key;
        @Column("setting_value")
        public String value;

        public Setting() {
        }
    }

    // ------------------------------------------------------------------ setup

    private static final String[] TITLES = {"a", "b", "c", "d"};

    private final TestKit t;
    private final String target;
    private final Database db;
    private final long seed = Long.getLong("tests.security.seed", 20261218L);

    private SecurityAuditTest(TestKit t, String target, Database db) {
        this.t = t;
        this.target = target;
        this.db = db;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("SecurityAuditTest " + target);
        File file = "sqlite".equals(target) ? TestKit.tempFile("securityaudit", ".db") : null;
        Database db = file != null ? TestKit.file(file) : TestKit.open(args);
        SecurityAuditTest test = new SecurityAuditTest(t, target, db);
        try {
            test.drop();
            Migration.migrate(db, Doc.class, Reserved.class, Setting.class, Owner.class);
            test.expressions();
            test.jdbcUrls();
            test.exportedSql();
            test.readOnly();
            test.modelQueries();
            test.drivers();
        } finally {
            TestKit.quietly(test::drop);
            TestKit.quietly(db::tryDisconnect);
        }
        t.done();
    }

    private void drop() throws Exception {
        for (String table : new String[] {"sa_docs", "sa_reserved", "sa_settings", "sa_owners", "sa_expr", "sa_export", "sa_float",
            "sa_dates"}) {
            db.tryExecuteVoid("DROP TABLE IF EXISTS " + table);
        }
    }

    private boolean postgres() {
        return "postgres".equals(target);
    }

    private boolean mysql() {
        return "mysql".equals(target);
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

    /** Runs {@code body} with the library's warnings (unknown columns and the like) kept off the console. */
    private static <V> V quiet(Callable<V> body) throws Exception {
        PrintStream err = System.err;
        System.setErr(new PrintStream(OutputStream.nullOutputStream()));
        try {
            return body.call();
        } finally {
            System.setErr(err);
        }
    }

    // ------------------------------------------------------------------ checked expressions

    /**
     * Index of the first comment marker, statement separator or MySQL comment outside quoted text in {@code sql}, or
     * {@code -1}.
     */
    static int unsafeAt(String sql) {
        char quote = 0;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == ';' || c == '#') {
                return i;
            } else if (i + 1 < sql.length()) {
                String two = sql.substring(i, i + 2);
                if (two.equals("--") || two.equals("/*") || two.equals("*/")) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** A random expression from the subset the checker documents. */
    private static String expression(Random random, int depth) {
        StringBuilder out = new StringBuilder(term(random, depth));
        int more = depth > 2 ? 0 : random.nextInt(3);
        for (int i = 0; i < more; i++) {
            out.append(' ').append("+-*/%".charAt(random.nextInt(5))).append(' ').append(term(random, depth + 1));
        }
        return out.toString();
    }

    private static String term(Random random, int depth) {
        int pick = depth > 3 ? random.nextInt(4) : random.nextInt(8);
        switch (pick) {
            case 0:
                return String.valueOf(random.nextInt(100));
            case 1:
                return new String[] {"id", "txt", "sa_expr.id", "\"txt\""}[random.nextInt(4)];
            case 2:
                return new String[] {"'a'", "'it''s'", "'x - y'", "'--'", "'/*'"}[random.nextInt(5)];
            case 3:
                return "-" + (random.nextBoolean() ? " " : "") + term(random, depth + 1);
            case 4:
                return "(" + expression(random, depth + 1) + ")";
            case 5:
                return "count(*)";
            default:
                String function = new String[] {"lower", "upper", "abs", "coalesce", "round", "length", "max"}
                        [random.nextInt(7)];
                return function + "(" + expression(random, depth + 1) + ")";
        }
    }

    private void expressions() throws Exception {
        db.tryExecuteVoid("CREATE TABLE sa_expr (id INTEGER, txt VARCHAR(20))");
        db.tryExecuteUpdate("INSERT INTO sa_expr (id, txt) VALUES (?, ?)", 7, "x");
        check("a double unary minus in a checked expression is not rendered as a comment marker", () -> {
            List<String> problems = new ArrayList<>();
            String[][] cases = {
                {"select", db.query().table("sa_expr").select("abs(- -2) AS v").toString()},
                {"orderBy", db.query().table("sa_expr").select("id").orderBy("abs(- -2)").toString()},
                {"groupBy", db.query().table("sa_expr").select("id").groupBy("abs(- -2)").toString()}
            };
            for (String[] entry : cases) {
                if (unsafeAt(entry[1]) >= 0) {
                    problems.add(entry[0] + " renders " + entry[1]);
                }
            }
            return problems.isEmpty() ? null : String.join("; ", problems);
        });
        check("abs(- -2) AS v keeps its meaning when executed (v = 2)", () -> {
            JsonArray rows = db.query().table("sa_expr").select("abs(- -2) AS v").getAsJsonArray();
            if (rows == null || rows.size() != 1) {
                return "the query failed or returned " + rows;
            }
            long v = rows.get(0).getAsJsonObject().get("v").getAsLong();
            return v == 2 ? null : "v = " + v;
        });
        check("abs(-(-2)) (written with parentheses) works and gives 2", () -> {
            JsonArray rows = db.query().table("sa_expr").select("abs(-(-2)) AS v").getAsJsonArray();
            return rows != null && rows.size() == 1 && rows.get(0).getAsJsonObject().get("v").getAsLong() == 2 ? null
                    : "returned " + rows;
        });
        check("3000 random accepted expressions are rendered without comment markers or separators", () -> {
            Random random = new Random(seed);
            int accepted = 0;
            int unsafe = 0;
            String first = null;
            for (int i = 0; i < 3000; i++) {
                String expression = expression(random, 0);
                String sql;
                try {
                    sql = db.query().table("sa_expr").select(expression + " AS v").toString();
                } catch (IllegalArgumentException refused) {
                    continue;
                }
                accepted++;
                if (unsafeAt(sql) >= 0) {
                    unsafe++;
                    if (first == null) {
                        first = expression + "  ->  " + sql;
                    }
                }
            }
            return unsafe == 0 && accepted > 1000 ? null
                    : unsafe + " of " + accepted + " accepted expressions rendered unsafely, e.g. " + first;
        });
    }

    // ------------------------------------------------------------------ JDBC URLs

    /** The JDBC URL and properties a database would connect with, captured instead of connecting. */
    private static final class Capture {
        final AtomicReference<String> url = new AtomicReference<>();
        final AtomicReference<Properties> props = new AtomicReference<>();
    }

    private static JsonObject config(String jdbc, String host, String database) {
        JsonObject config = new JsonObject();
        config.addProperty("jdbc", jdbc);
        config.addProperty("host", host);
        config.addProperty("port", PostgreSQL.JDBC.equals(jdbc) ? 5432 : 3306);
        config.addProperty("user", "app");
        config.addProperty("password", "s3cret&ApplicationName=x");
        config.addProperty("database", database);
        return config;
    }

    private static String capture(Database database, Capture capture) {
        try {
            database.tryConnect();
        } catch (SQLException expected) {
            // the capture refuses to connect
        }
        return capture.url.get();
    }

    private static Database capturingPostgres(JsonObject config, Capture capture) {
        return new PostgreSQL(config) {
            @Override
            protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
                capture.url.set(url);
                capture.props.set(props);
                throw new SQLException("captured by the test");
            }
        };
    }

    private static Database capturingMysql(JsonObject config, Capture capture) {
        return new MySQL(config) {
            @Override
            protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
                capture.url.set(url);
                capture.props.set(props);
                throw new SQLException("captured by the test");
            }
        };
    }

    /** Driver properties PostgreSQL's own parser reads from {@code url}, or {@code null} when it refuses the URL. */
    private static Properties parsePostgres(String url) {
        return url == null ? null : org.postgresql.Driver.parseURL(url, new Properties());
    }

    /** Driver properties MySQL's own parser reads from {@code url}, or {@code null} when it refuses the URL. */
    private static Properties parseMysql(String url) {
        if (url == null) {
            return null;
        }
        try {
            return com.mysql.cj.conf.ConnectionUrl.getConnectionUrlInstance(url, new Properties()).getMainHost()
                    .exposeAsProperties();
        } catch (RuntimeException refused) {
            return null;
        }
    }

    private void jdbcUrls() {
        if (!"sqlite".equals(target)) {
            return; // driver-side parsing only: running it once is enough
        }
        check("PostgreSQL: '?' and '&' in the database name do not add driver properties to the URL", () -> {
            Capture capture = new Capture();
            String url = capture(capturingPostgres(config(PostgreSQL.JDBC, "localhost", "app?ApplicationName=injected&"),
                    capture), capture);
            Properties parsed = parsePostgres(url);
            return parsed == null || !"injected".equals(parsed.getProperty("ApplicationName")) ? null
                    : "URL " + url + " sets ApplicationName=injected";
        });
        check("PostgreSQL: a host with '/' and '?' does not choose the database or driver properties", () -> {
            Capture capture = new Capture();
            String url = capture(capturingPostgres(config(PostgreSQL.JDBC, "localhost:5432/other?ApplicationName=injected&x=",
                    "app"), capture), capture);
            Properties parsed = parsePostgres(url);
            return parsed == null || (!"injected".equals(parsed.getProperty("ApplicationName"))
                    && !"other".equals(parsed.getProperty("PGDBNAME"))) ? null
                    : "URL " + url + " connects to database " + parsed.getProperty("PGDBNAME") + " with ApplicationName="
                    + parsed.getProperty("ApplicationName");
        });
        check("MySQL: '?' in the database name does not enable driver properties such as allowLoadLocalInfile", () -> {
            Capture capture = new Capture();
            String url = capture(capturingMysql(config(MySQL.JDBC, "localhost", "app?allowLoadLocalInfile=true"), capture),
                    capture);
            Properties parsed = parseMysql(url);
            return parsed == null || !"true".equalsIgnoreCase(parsed.getProperty("allowLoadLocalInfile")) ? null
                    : "URL " + url + " sets allowLoadLocalInfile=true";
        });
        check("database names with '?', '&', '/', '#', spaces and accents reach the drivers unchanged", () -> {
            List<String> problems = new ArrayList<>();
            for (String name : new String[] {"app?ApplicationName=injected&", "a/b", "a#b", "my db", "a%20b", "a+b",
                "ação", "x;y"}) {
                Capture pg = new Capture();
                Properties parsed = parsePostgres(capture(capturingPostgres(config(PostgreSQL.JDBC, "localhost", name), pg), pg));
                Capture my = new Capture();
                String myUrl = capture(capturingMysql(config(MySQL.JDBC, "localhost", name), my), my);
                String myName = myUrl == null ? null
                        : com.mysql.cj.conf.ConnectionUrl.getConnectionUrlInstance(myUrl, new Properties()).getDatabase();
                if (parsed == null || !name.equals(parsed.getProperty("PGDBNAME")) || !name.equals(myName)) {
                    problems.add(name + " -> PostgreSQL " + (parsed == null ? null : parsed.getProperty("PGDBNAME"))
                            + ", MySQL " + myName);
                }
            }
            return problems.isEmpty() ? null : String.join("; ", problems);
        });
        check("a host with '/', '?', '&', '#', '@' or spaces is refused with SQL state 08001", () -> {
            List<String> problems = new ArrayList<>();
            for (String host : new String[] {"localhost:5432/other?x=", "evil.example?a=b", "host&x=1", "host#x",
                "user@host", "my host", ""}) {
                if (host.isEmpty()) {
                    continue;
                }
                Database database = new PostgreSQL(config(PostgreSQL.JDBC, host, "app"));
                try {
                    database.tryConnect();
                    problems.add(host + " connected");
                } catch (SQLException error) {
                    if (!"08001".equals(error.getSQLState()) || !error.getMessage().startsWith("Invalid host")) {
                        problems.add(host + ": " + error.getSQLState() + " " + error.getMessage());
                    }
                }
            }
            return problems.isEmpty() ? null : String.join("; ", problems);
        });
        check("host names, IPv4, bracketed IPv6, host:port and comma-separated hosts are still accepted", () -> {
            List<String> problems = new ArrayList<>();
            for (String host : new String[] {"localhost", "db-1.example.com", "10.0.0.5", "[::1]", "[fe80::1]:5433",
                "db1:5432,db2:5433", "my_host"}) {
                Capture pg = new Capture();
                Properties parsed = parsePostgres(capture(capturingPostgres(config(PostgreSQL.JDBC, host, "app"), pg), pg));
                if (parsed == null || !"app".equals(parsed.getProperty("PGDBNAME"))) {
                    problems.add(host + " -> " + pg.url.get());
                }
            }
            return problems.isEmpty() ? null : String.join("; ", problems);
        });
        check("SQLite: a database path with '?' (driver settings such as enable_load_extension) is refused", () -> {
            File dir = TestKit.tempFile("sapath", ".db").getParentFile();
            Database sqlite = new SQLite(new File(dir, "sa_path.db").getAbsolutePath() + "?enable_load_extension=true");
            try {
                sqlite.tryConnect();
                TestKit.quietly(sqlite::tryDisconnect);
                return "connected";
            } catch (SQLException error) {
                return "08001".equals(error.getSQLState()) ? null : error.getSQLState() + " " + error.getMessage();
            }
        });
        check("SQLite: ordinary paths and :memory: still connect", () -> {
            File file = TestKit.tempFile("sa path with spaces", ".db");
            for (String path : new String[] {file.getAbsolutePath(), ":memory:"}) {
                Database sqlite = new SQLite(path);
                sqlite.tryConnect();
                boolean ok = sqlite.isConnected();
                sqlite.tryDisconnect();
                if (!ok) {
                    return path + " did not connect";
                }
            }
            return null;
        });
        check("user and password are passed as properties, never written into the URL", () -> {
            Capture pg = new Capture();
            String pgUrl = capture(capturingPostgres(config(PostgreSQL.JDBC, "localhost", "app"), pg), pg);
            Capture my = new Capture();
            String myUrl = capture(capturingMysql(config(MySQL.JDBC, "localhost", "app"), my), my);
            for (String url : new String[] {pgUrl, myUrl}) {
                if (url == null || url.contains("s3cret") || url.contains("user=")) {
                    return "URL " + url;
                }
            }
            return null;
        });
        check("a plain configuration still builds the expected URLs", () -> {
            Capture pg = new Capture();
            Properties parsed = parsePostgres(capture(capturingPostgres(config(PostgreSQL.JDBC, "db.local", "app"), pg), pg));
            Capture my = new Capture();
            Properties mine = parseMysql(capture(capturingMysql(config(MySQL.JDBC, "db.local", "app"), my), my));
            return parsed != null && "app".equals(parsed.getProperty("PGDBNAME")) && "db.local".equals(parsed.getProperty("PGHOST"))
                    && mine != null ? null : "PostgreSQL " + parsed + " / MySQL " + mine;
        });
    }

    // ------------------------------------------------------------------ exported SQL

    private static final String[] EXPORTED = {
        "plain", "it's", "two '' quotes", "back\\slash", "ends with \\", "\\' together", "line\nbreak", "tab\tand\rCR",
        "-- not a comment", "/* nor this */", "semi; colon", "$$dollar$$", "unicode ação 日本 🙂", "\"double\" `back`"
    };

    /** Exports {@code table} with {@code getAsInsertSql}, empties it, runs the script and returns the rows again. */
    private JsonArray exportAndLoad(String table, String columns, Database runner) throws Exception {
        String script = db.query().table(table).select(columns.split(",")).orderBy("id").tryGetAsInsertSql();
        if (script == null) {
            throw new IllegalStateException("nothing exported");
        }
        db.tryExecuteVoid("DELETE FROM " + table);
        runner.tryExecuteVoid(script);
        return db.query().table(table).select(columns.split(",")).orderBy("id").getAsJsonArray();
    }

    private String sameTexts(JsonArray rows) {
        if (rows == null || rows.size() != EXPORTED.length) {
            return "loaded " + (rows == null ? null : rows.size()) + " rows of " + EXPORTED.length;
        }
        List<String> wrong = new ArrayList<>();
        for (int i = 0; i < EXPORTED.length; i++) {
            JsonElement value = rows.get(i).getAsJsonObject().get("txt");
            String text = value == null || value.isJsonNull() ? null : value.getAsString();
            if (!EXPORTED[i].equals(text)) {
                wrong.add("row " + i + ": expected " + new com.google.gson.Gson()
                        .toJson(EXPORTED[i]) + ", loaded " + new com.google.gson.Gson().toJson(text));
            }
        }
        return wrong.isEmpty() ? null : String.join("; ", wrong);
    }

    private void fillExport() throws Exception {
        db.tryExecuteVoid("DELETE FROM sa_export");
        for (int i = 0; i < EXPORTED.length; i++) {
            db.tryExecuteUpdate("INSERT INTO sa_export (id, txt) VALUES (?, ?)", i, EXPORTED[i]);
        }
    }

    private void exportedSql() throws Exception {
        db.tryExecuteVoid("CREATE TABLE sa_export (id INTEGER, txt " + (mysql() ? "VARCHAR(200)" : "TEXT") + ")");
        check("getAsInsertSql loads back quotes, backslashes, line breaks and unicode exactly", () -> {
            fillExport();
            return sameTexts(exportAndLoad("sa_export", "id,txt", db));
        });
        if ("sqlite".equals(target)) {
            check("getAsInsertSql exports infinities of SQLite as loadable values (NaN is stored as NULL)", () -> {
                db.tryExecuteVoid("CREATE TABLE sa_float (id INTEGER, v REAL)");
                double[] values = {1.5, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
                for (int i = 0; i < values.length; i++) {
                    db.tryExecuteUpdate("INSERT INTO sa_float (id, v) VALUES (?, ?)", i, values[i]);
                }
                db.tryExecuteUpdate("INSERT INTO sa_float (id, v) VALUES (?, ?)", 3, Double.NaN);
                JsonArray rows = exportAndLoad("sa_float", "id,v", db);
                if (rows == null || rows.size() != 4) {
                    return "loaded " + rows;
                }
                for (int i = 0; i < values.length; i++) {
                    JsonElement loaded = rows.get(i).getAsJsonObject().get("v");
                    double number = loaded == null || loaded.isJsonNull() ? Double.NaN
                            : loaded.getAsJsonPrimitive().isNumber() ? loaded.getAsDouble()
                            : Double.parseDouble(loaded.getAsString().replace("Inf", "Infinity"));
                    if (Double.compare(number, values[i]) != 0) {
                        return "row " + i + ": " + loaded + " instead of " + values[i];
                    }
                }
                JsonElement nan = rows.get(3).getAsJsonObject().get("v");
                return nan == null || nan.isJsonNull() ? null : "NaN row loaded " + nan;
            });
        }
        if (postgres()) {
            check("getAsInsertSql loads back the same texts when PostgreSQL runs with standard_conforming_strings = off",
                    () -> {
                fillExport();
                Database legacy = TestKit.open(new String[] {"postgres"});
                try {
                    legacy.tryExecuteVoid("SET standard_conforming_strings = off");
                    legacy.tryExecuteVoid("SET escape_string_warning = off");
                    return sameTexts(exportAndLoad("sa_export", "id,txt", legacy));
                } finally {
                    TestKit.quietly(legacy::tryDisconnect);
                }
            });
            check("getAsInsertSql exports NaN and infinities of double precision as loadable values", () -> {
                db.tryExecuteVoid("CREATE TABLE sa_float (id INTEGER, v DOUBLE PRECISION)");
                double[] values = {1.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
                for (int i = 0; i < values.length; i++) {
                    db.tryExecuteUpdate("INSERT INTO sa_float (id, v) VALUES (?, ?)", i, values[i]);
                }
                JsonArray rows = exportAndLoad("sa_float", "id,v", db);
                if (rows == null || rows.size() != values.length) {
                    return "loaded " + rows;
                }
                for (int i = 0; i < values.length; i++) {
                    double loaded = rows.get(i).getAsJsonObject().get("v").getAsDouble();
                    if (Double.compare(loaded, values[i]) != 0) {
                        return "row " + i + ": " + loaded + " instead of " + values[i];
                    }
                }
                return null;
            });
            check("getAsInsertSql exports date, time, timestamp (with microseconds) and timestamptz columns that load back"
                    + " unchanged, also in a session with another time zone", () -> {
                db.tryExecuteVoid("CREATE TABLE sa_dates (id INTEGER, d DATE, tm TIME, ts TIMESTAMP, tz TIMESTAMPTZ)");
                db.tryExecuteVoid("INSERT INTO sa_dates VALUES (1, DATE '2026-12-18', TIME '23:59:58.25', "
                        + "TIMESTAMP '2026-12-18 13:14:15.123456', TIMESTAMPTZ '2026-12-18 13:14:15.5+00')");
                String read = "SELECT d::text AS d, tm::text AS tm, ts::text AS ts, (tz AT TIME ZONE 'UTC')::text AS tz"
                        + " FROM sa_dates";
                String before = db.tryExecuteAsJson(read).toString();
                String script = db.query().table("sa_dates").select("id", "d", "tm", "ts", "tz").tryGetAsInsertSql();
                db.tryExecuteVoid("DELETE FROM sa_dates");
                Database elsewhere = TestKit.open(new String[] {"postgres"});
                try {
                    elsewhere.tryExecuteVoid("SET TIME ZONE 'Asia/Tokyo'");
                    elsewhere.tryExecuteVoid(script);
                } finally {
                    TestKit.quietly(elsewhere::tryDisconnect);
                }
                String after = db.tryExecuteAsJson(read).toString();
                return before.equals(after) ? null : "before " + before + ", after " + after + " (script " + script + ")";
            });
        }
    }

    // ------------------------------------------------------------------ read-only connections

    private void readOnly() throws Exception {
        if (mysql()) {
            return; // the same code path; MySQL refuses writes on read-only connections too, but needs its own setup
        }
        check("a read-only connection stays read-only after an automatic reconnection", () -> {
            Database reader = connectAgain(true);
            try {
                reader.getConnection().close(); // lost: the next statement reconnects on its own
                reader.tryExecuteAsJson("SELECT 1 AS one");
                boolean readOnly = reader.isReadOnly() && reader.getAutoReconnectCount() == 1;
                String write = writeRefused(reader);
                return readOnly && write == null ? null : "read-only " + reader.isReadOnly() + ", reconnections "
                        + reader.getAutoReconnectCount() + ", " + write;
            } finally {
                TestKit.quietly(reader::tryDisconnect);
            }
        });
        if (postgres()) {
            check("a connection made read-only with setReadOnly(true) stays read-only after an automatic reconnection",
                    () -> {
                Database reader = connectAgain(false);
                try {
                    reader.trySetReadOnly(true);
                    reader.getConnection().close();
                    reader.tryExecuteAsJson("SELECT 1 AS one");
                    String write = writeRefused(reader);
                    return reader.isReadOnly() && write == null ? null : "read-only " + reader.isReadOnly() + ", " + write;
                } finally {
                    TestKit.quietly(reader::tryDisconnect);
                }
            });
        }
        check("an explicit read/write connect after a read-only one is read/write again", () -> {
            Database database = connectAgain(true);
            try {
                database.tryConnect(false);
                database.getConnection().close();
                database.tryExecuteAsJson("SELECT 1 AS one");
                return !database.isReadOnly() ? null : "still read-only";
            } finally {
                TestKit.quietly(database::tryDisconnect);
            }
        });
    }

    /** A second connection to the database under test, opened read-only or not. */
    private Database connectAgain(boolean readOnly) throws SQLException {
        Database database = "sqlite".equals(target) ? new SQLite(db.getDatabase()) : TestKit.open(new String[] {target});
        if (database.isConnected()) {
            database.tryDisconnect();
        }
        database.tryConnect(readOnly);
        return database;
    }

    /** {@code null} when an insert through {@code database} fails, a description otherwise. */
    private static String writeRefused(Database database) {
        try {
            database.tryExecuteUpdate("INSERT INTO sa_settings (setting_key, setting_value) VALUES (?, ?)", "ro", "x");
            return "an insert worked";
        } catch (Exception expected) {
            return null;
        }
    }

    // ------------------------------------------------------------------ model queries

    private List<Doc> docs = new ArrayList<>();

    private void fillDocs() throws Exception {
        db.tryExecuteVoid("DELETE FROM sa_docs");
        docs.clear();
        for (int i = 0; i < 40; i++) {
            Doc doc = new Doc(db);
            doc.tenant = i % 2 == 0 ? 1 : 2;
            doc.title = TITLES[i % 4 == 3 ? 3 : (i / 2) % 3];
            doc.secret = "s" + i;
            doc.tryInsert();
            docs.add(doc);
        }
    }

    private Set<Long> ids(QueryModel<Doc> query) throws Exception {
        Set<Long> ids = new TreeSet<>();
        for (Doc doc : query.tryGet()) {
            ids.add(doc.id);
        }
        return ids;
    }

    /** Ids of the documents of tenant 1, or of every tenant when {@code tenant} is {@code null}. */
    private Set<Long> expected(Integer tenant, JsonElement where) {
        Set<Long> ids = new TreeSet<>();
        for (Doc doc : docs) {
            Boolean match = where == null ? null : evaluate(where, doc, false);
            if ((tenant == null || tenant.equals(doc.tenant)) && (match == null || match)) {
                ids.add(doc.id);
            }
        }
        return ids;
    }

    /** In-memory meaning of a JSON condition: {@code null} when every part is left out (unknown or refused). */
    private static Boolean evaluate(JsonElement element, Doc doc, boolean or) {
        List<Boolean> parts = new ArrayList<>();
        if (element.isJsonArray()) {
            for (JsonElement part : element.getAsJsonArray()) {
                // the library leaves out parts of an array that are not objects (a nested array, for example)
                parts.add(part.isJsonObject() ? evaluate(part, doc, false) : null);
            }
        } else {
            for (java.util.Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                parts.add(entry(entry.getKey(), entry.getValue(), doc));
            }
        }
        return combine(parts, or);
    }

    private static Boolean combine(List<Boolean> parts, boolean or) {
        Boolean result = null;
        for (Boolean part : parts) {
            if (part == null) {
                continue;
            }
            result = result == null ? part : or ? result || part : result && part;
        }
        return result;
    }

    private static Boolean entry(String key, JsonElement value, Doc doc) {
        if (key.equals("or")) {
            if (value.isJsonObject()) {
                List<Boolean> parts = new ArrayList<>();
                for (java.util.Map.Entry<String, JsonElement> item : value.getAsJsonObject().entrySet()) {
                    parts.add(entry(item.getKey(), item.getValue(), doc));
                }
                return combine(parts, true);
            }
            List<Boolean> parts = new ArrayList<>();
            for (JsonElement part : value.getAsJsonArray()) {
                parts.add(part.isJsonObject() ? evaluate(part, doc, false) : null);
            }
            return combine(parts, true);
        }
        if (key.equals("and")) {
            return evaluate(value, doc, false);
        }
        if (!key.equals("title") && !key.equals("id")) {
            return null; // unknown or not selectable: left out
        }
        Object actual = key.equals("title") ? doc.title : doc.id;
        if (value.isJsonArray()) {
            return in(actual, value.getAsJsonArray());
        }
        if (value.isJsonPrimitive()) {
            return same(actual, value);
        }
        List<Boolean> parts = new ArrayList<>();
        for (java.util.Map.Entry<String, JsonElement> op : value.getAsJsonObject().entrySet()) {
            parts.add(operator(op.getKey(), op.getValue(), actual));
        }
        return combine(parts, false);
    }

    private static boolean same(Object actual, JsonElement value) {
        return actual instanceof Long ? value.getAsLong() == (Long) actual : value.getAsString().equals(actual);
    }

    private static boolean in(Object actual, JsonArray values) {
        for (JsonElement value : values) {
            if (same(actual, value)) {
                return true;
            }
        }
        return false;
    }

    private static Boolean operator(String op, JsonElement value, Object actual) {
        boolean number = actual instanceof Long;
        switch (op) {
            case "<>":
            case "!=":
                return !same(actual, value);
            case "in":
                return in(actual, value.getAsJsonArray());
            case "not in":
                return !in(actual, value.getAsJsonArray());
            case ">":
                return number ? (Long) actual > value.getAsLong() : null;
            case "<":
                return number ? (Long) actual < value.getAsLong() : null;
            case ">=":
                return number ? (Long) actual >= value.getAsLong() : null;
            case "<=":
                return number ? (Long) actual <= value.getAsLong() : null;
            case "between":
                long low = value.getAsJsonArray().get(0).getAsLong();
                long high = value.getAsJsonArray().get(1).getAsLong();
                return number ? (Long) actual >= low && (Long) actual <= high : null;
            case "like":
                return number ? null : ((String) actual).startsWith(value.getAsString().replace("%", ""));
            default:
                return null; // regex and other refused operators are left out
        }
    }

    private static JsonArray titles(Random random) {
        JsonArray array = new JsonArray();
        int size = 1 + random.nextInt(2);
        for (int i = 0; i < size; i++) {
            array.add(TITLES[random.nextInt(TITLES.length)]);
        }
        return array;
    }

    private static JsonObject leaf(Random random) {
        JsonObject leaf = new JsonObject();
        JsonObject op = new JsonObject();
        switch (random.nextInt(13)) {
            case 0:
                leaf.addProperty("title", TITLES[random.nextInt(TITLES.length)]);
                return leaf;
            case 1:
                op.addProperty(random.nextBoolean() ? "<>" : "!=", TITLES[random.nextInt(TITLES.length)]);
                break;
            case 2:
                leaf.add("title", titles(random));
                return leaf;
            case 3:
                op.add("in", titles(random));
                break;
            case 4:
                op.add("not in", titles(random));
                break;
            case 5:
                op.addProperty(random.nextBoolean() ? ">" : "<", random.nextInt(42));
                leaf.add("id", op);
                return leaf;
            case 6:
                op.addProperty(">=", random.nextInt(20));
                op.addProperty("<=", 15 + random.nextInt(25));
                leaf.add("id", op);
                return leaf;
            case 7:
                JsonArray range = new JsonArray();
                int low = random.nextInt(30);
                range.add(low);
                range.add(low + random.nextInt(15));
                op.add("between", range);
                leaf.add("id", op);
                return leaf;
            case 8:
                leaf.addProperty("nope", 1);
                return leaf;
            case 9:
                leaf.addProperty("secret", "s" + random.nextInt(40));
                return leaf;
            case 10:
                op.addProperty("regex", "a");
                break;
            case 11:
                op.addProperty("like", TITLES[random.nextInt(TITLES.length)] + "%");
                break;
            default:
                op.addProperty("like", "1%");
                leaf.add("id", op);
                return leaf;
        }
        leaf.add("title", op);
        return leaf;
    }

    private static JsonElement tree(Random random, int depth) {
        if (depth >= 3 || random.nextInt(10) < 4) {
            return leaf(random);
        }
        JsonArray parts = new JsonArray();
        int size = 1 + random.nextInt(3);
        for (int i = 0; i < size; i++) {
            parts.add(tree(random, depth + 1));
        }
        switch (random.nextInt(5)) {
            case 0: {
                JsonObject or = new JsonObject();
                or.add("or", parts);
                return or;
            }
            case 1: {
                JsonObject and = new JsonObject();
                and.add("and", parts);
                return and;
            }
            case 2: {
                JsonObject alternatives = new JsonObject();
                JsonObject title = leaf(random);
                JsonObject id = new JsonObject();
                id.addProperty("<", random.nextInt(42));
                alternatives.add("title", title.has("title") ? title.get("title") : JsonParser.parseString("\"a\""));
                alternatives.add("id", id);
                JsonObject or = new JsonObject();
                or.add("or", alternatives);
                return or;
            }
            case 3: {
                JsonObject both = new JsonObject();
                JsonObject one = leaf(random);
                JsonObject two = leaf(random);
                for (java.util.Map.Entry<String, JsonElement> entry : one.entrySet()) {
                    both.add(entry.getKey(), entry.getValue());
                }
                for (java.util.Map.Entry<String, JsonElement> entry : two.entrySet()) {
                    if (!both.has(entry.getKey())) {
                        both.add(entry.getKey(), entry.getValue());
                    }
                }
                return both;
            }
            default:
                return parts;
        }
    }

    private void modelQueries() throws Exception {
        fillDocs();
        check("1500 random JSON filters match an in-memory evaluation and never leave the application's tenant filter",
                () -> quiet(() -> {
            Random random = new Random(seed + 1);
            int wrong = 0;
            int widened = 0;
            int failed = 0;
            String first = null;
            for (int i = 0; i < 1500; i++) {
                JsonElement where = tree(random, 0);
                JsonObject json = new JsonObject();
                json.add("where", where);
                int mode = i % 3; // 0: tenant before the JSON, 1: after it, 2: no tenant filter
                Integer tenant = mode == 2 ? null : 1;
                Set<Long> got;
                try {
                    QueryModel<Doc> query = Model.query(Doc.class, db);
                    if (mode == 0) {
                        query.where("tenant", 1);
                    }
                    query.query(json);
                    if (mode == 1) {
                        query.where("tenant", 1);
                    }
                    got = ids(query);
                } catch (Exception error) {
                    failed++;
                    if (first == null) {
                        first = "failed: " + json + " (" + error + ")";
                    }
                    continue;
                }
                Set<Long> want = expected(tenant, where);
                if (!got.equals(want)) {
                    wrong++;
                    if (tenant != null && !expected(tenant, null).containsAll(got)) {
                        widened++;
                    }
                    if (first == null) {
                        first = "mode " + mode + " " + json + " returned " + got + " instead of " + want;
                    }
                }
            }
            return wrong == 0 && failed == 0 ? null
                    : wrong + " wrong results (" + widened + " outside the tenant), " + failed + " errors; first: " + first;
        }));
        check("columns that are not selectable cannot be filtered, sorted or selected whatever their spelling", () -> quiet(() -> {
            Set<Long> all = ids(Model.query(Doc.class, db).where("tenant", 1));
            List<String> problems = new ArrayList<>();
            for (String name : new String[] {"secret", "SECRET", "Secret", " secret", "secret ", "\u017Fecret",
                "secret\u0000", "sa_docs.secret", "\"secret\""}) {
                JsonObject json = JsonParser.parseString("{\"where\": {}, \"orderBy\": {}, \"select\": []}").getAsJsonObject();
                json.getAsJsonObject("where").addProperty(name, "s0");
                json.getAsJsonObject("orderBy").addProperty(name, "desc");
                json.getAsJsonArray("select").add(name);
                json.getAsJsonArray("select").add("id");
                QueryModel<Doc> query = Model.query(Doc.class, db).where("tenant", 1);
                query.query(json);
                List<Doc> list = query.tryGet();
                Set<Long> got = new TreeSet<>();
                for (Doc doc : list) {
                    got.add(doc.id);
                    if (doc.secret != null) {
                        problems.add(name + " read the secret");
                        break;
                    }
                }
                if (!got.equals(all)) {
                    problems.add(name + " filtered the rows to " + got);
                }
            }
            return problems.isEmpty() ? null : String.join("; ", problems);
        }));
        check("a JSON join cannot compare with a column the joined model does not let clients select", () -> quiet(() -> {
            db.tryExecuteVoid("DELETE FROM sa_owners");
            Owner owner = new Owner(db);
            owner.name = "owner";
            owner.token = "c"; // equal to the title of some documents
            owner.tryInsert();
            Set<Long> all = ids(Model.query(Doc.class, db).where("tenant", 1));
            QueryModel<Doc> query = Model.query(Doc.class, db).allowJsonJoins(Owner.class).where("tenant", 1);
            query.query(JsonParser.parseString("{\"join\": {\"table\": \"sa_owners\", \"type\": \"inner\","
                    + " \"on\": {\"title\": \"token\"}}}").getAsJsonObject());
            Set<Long> got = ids(query);
            return got.equals(all) ? null : "the join on the hidden token kept only " + got.size() + " of " + all.size()
                    + " documents, so the client learns which titles equal a token";
        }));
        check("a JSON join on a selectable column of the joined model still works", () -> quiet(() -> {
            db.tryExecuteVoid("DELETE FROM sa_owners");
            Owner owner = new Owner(db);
            owner.name = "a";
            owner.token = "zzz";
            owner.tryInsert();
            QueryModel<Doc> query = Model.query(Doc.class, db).allowJsonJoins(Owner.class).where("tenant", 1);
            query.query(JsonParser.parseString("{\"join\": {\"table\": \"sa_owners\", \"type\": \"inner\","
                    + " \"on\": {\"title\": \"name\"}}}").getAsJsonObject());
            Set<Long> got = ids(query);
            Set<Long> titledA = new TreeSet<>();
            for (Doc doc : docs) {
                if (doc.tenant == 1 && "a".equals(doc.title)) {
                    titledA.add(doc.id);
                }
            }
            return !titledA.isEmpty() && got.equals(titledA) ? null : "returned " + got + " instead of " + titledA;
        }));
        check("an empty IN list matches no row (whereIn API)", () -> {
            Set<Long> got = ids(Model.query(Doc.class, db).where("tenant", 1).whereIn("id", new ArrayList<>()));
            return got.isEmpty() ? null : "matched " + got.size() + " rows";
        });
        check("an empty NOT IN list keeps every row (whereNotIn API)", () -> {
            Set<Long> got = ids(Model.query(Doc.class, db).where("tenant", 1).whereNotIn("id", new ArrayList<>()));
            return got.equals(expected(1, null)) ? null : "matched " + got;
        });
        check("an empty \"in\" in a JSON filter matches no row instead of being dropped", () -> quiet(() -> {
            QueryModel<Doc> query = Model.query(Doc.class, db).where("tenant", 1);
            query.query(JsonParser.parseString("{\"where\": {\"id\": {\"in\": []}}}").getAsJsonObject());
            Set<Long> got = ids(query);
            return got.isEmpty() ? null : "matched " + got.size() + " rows (the condition was left out)";
        }));
        check("an empty JSON array as the value of a column matches no row instead of being dropped", () -> quiet(() -> {
            QueryModel<Doc> query = Model.query(Doc.class, db).where("tenant", 1);
            query.query(JsonParser.parseString("{\"where\": {\"title\": []}}").getAsJsonObject());
            Set<Long> got = ids(query);
            return got.isEmpty() ? null : "matched " + got.size() + " rows (the condition was left out)";
        }));
        check("delete() and update() of a model whose primary key is null touch no row", () -> {
            db.tryExecuteVoid("DELETE FROM sa_settings");
            db.tryExecuteUpdate("INSERT INTO sa_settings (setting_key, setting_value) VALUES (?, ?)", "a", "1");
            Setting none = Model.newInstance(Setting.class, db);
            none.value = "changed";
            boolean deleted = quiet(() -> none.delete());
            boolean updated = quiet(() -> none.update());
            Doc doc = new Doc(db);
            doc.title = "changed";
            boolean docUpdated = quiet(() -> doc.update());
            boolean docDeleted = quiet(() -> doc.delete());
            long settings = db.tryExecuteAsJson("SELECT COUNT(*) AS c FROM sa_settings").get(0).getAsJsonObject().get("c").getAsLong();
            long changed = db.tryExecuteAsJson("SELECT COUNT(*) AS c FROM sa_docs WHERE title = 'changed'").get(0)
                    .getAsJsonObject().get("c").getAsLong();
            long left = db.tryExecuteAsJson("SELECT COUNT(*) AS c FROM sa_docs").get(0).getAsJsonObject().get("c").getAsLong();
            return !deleted && !updated && !docUpdated && !docDeleted && settings == 1 && changed == 0 && left == docs.size()
                    ? null : "deleted " + deleted + ", updated " + updated + ", doc updated " + docUpdated + ", doc deleted "
                    + docDeleted + ", settings " + settings + ", docs changed " + changed + ", docs left " + left;
        });
        check("reserved words and upper case letters as column names work through insert, query, JSON, update and delete",
                () -> quiet(() -> {
            Reserved row = new Reserved(db);
            row.order = 3;
            row.group = "g";
            row.select = "s";
            row.user = "u";
            row.from = "f";
            row.limit = 9;
            row.camel = "Camel";
            row.tryInsert();
            QueryModel<Reserved> query = Model.query(Reserved.class, db);
            query.where("order", 3).where("group", "g").orderBy("limit", "DESC");
            List<Reserved> found = query.tryGet();
            QueryModel<Reserved> json = Model.query(Reserved.class, db);
            json.query(JsonParser.parseString("{\"where\": {\"select\": \"s\", \"CamelCase\": \"Camel\", \"from\": \"f\"},"
                    + " \"orderBy\": {\"user\": \"asc\"}, \"select\": [\"id\", \"limit\", \"CamelCase\"]}").getAsJsonObject());
            List<Reserved> viaJson = json.tryGet();
            row.limit = 10;
            row.camel = "Other";
            boolean updated = row.update();
            Reserved again = Model.query(Reserved.class, db).tryGet(row.id);
            boolean deleted = row.delete();
            return found.size() == 1 && viaJson.size() == 1 && viaJson.get(0).limit == 9
                    && "Camel".equals(viaJson.get(0).camel) && updated && again != null && again.limit == 10
                    && "Other".equals(again.camel) && deleted ? null
                    : "found " + found.size() + ", json " + viaJson.size() + ", updated " + updated + ", reread "
                    + (again == null ? null : again.limit + "/" + again.camel) + ", deleted " + deleted;
        }));
    }

    // ------------------------------------------------------------------ drivers

    /** Compares dotted versions numerically. */
    static int compareVersions(String a, String b) {
        String[] x = a.split("[.-]");
        String[] y = b.split("[.-]");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length && x[i].matches("\\d+") ? Integer.parseInt(x[i]) : 0;
            int q = i < y.length && y[i].matches("\\d+") ? Integer.parseInt(y[i]) : 0;
            if (p != q) {
                return Integer.compare(p, q);
            }
        }
        return 0;
    }

    private void drivers() {
        if (!"sqlite".equals(target)) {
            return; // the versions are the same whatever the target
        }
        check("pgjdbc is newer than CVE-2024-1597 (42.7.2) and CVE-2025-49146 (42.7.7)", () -> {
            String version = org.postgresql.util.DriverInfo.DRIVER_VERSION;
            return compareVersions(version, "42.7.7") >= 0 ? null : "pgjdbc " + version;
        });
        check("sqlite-jdbc is newer than CVE-2023-32697 (3.41.2.2)", () -> {
            String version = org.sqlite.SQLiteJDBCLoader.getVersion();
            return version != null && compareVersions(version, "3.41.2.2") >= 0 ? null : "sqlite-jdbc " + version;
        });
        check("MySQL Connector/J is outside the versions of the 2026 CVEs (9.7.0-9.7.1, 26.7.0)", () -> {
            String version = com.mysql.cj.Constants.CJ_VERSION;
            boolean affected = version.startsWith("9.7.0") || version.startsWith("9.7.1") || version.equals("26.7.0");
            return !affected ? null : "Connector/J " + version;
        });
        check("Gson is newer than CVE-2022-25647 (2.8.9) and limits nesting when parsing", () -> {
            StringBuilder deep = new StringBuilder();
            for (int i = 0; i < 100000; i++) {
                deep.append('[');
            }
            try {
                JsonParser.parseString(deep.toString());
                return "a 100000-level array was parsed";
            } catch (StackOverflowError overflow) {
                return "StackOverflowError while parsing deep JSON";
            } catch (RuntimeException refused) {
                return null;
            }
        });
    }
}
