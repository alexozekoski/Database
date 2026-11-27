package github.alexozk.database;

import java.io.File;
import java.io.IOException;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Objects;

/**
 * Minimal assertion helpers shared by the framework-free test suites.
 *
 * <p>
 * Every check is printed as {@code PASS n: description} or
 * {@code FAIL n: description}. Failures do not stop the suite; {@link #done()}
 * throws an {@link AssertionError} at the end when at least one check failed,
 * so {@code RunAllTest} reports the suite as FAIL.</p>
 */
final class TestKit {

    @FunctionalInterface
    interface ThrowingRunnable {

        void run() throws Exception;
    }

    private final String suite;
    private int checks;
    private int failures;

    TestKit(String suite) {
        this.suite = suite;
    }

    void check(boolean ok, String description) {
        checks++;
        if (!ok) {
            failures++;
        }
        System.out.println((ok ? "PASS " : "FAIL ") + checks + ": " + description);
    }

    void equal(Object actual, Object expected, String description) {
        boolean ok;
        if (actual instanceof Number && expected instanceof Number) {
            Number a = (Number) actual;
            Number e = (Number) expected;
            ok = isDecimal(a) || isDecimal(e)
                    ? Math.abs(a.doubleValue() - e.doubleValue()) < 1e-9
                    : a.longValue() == e.longValue();
        } else {
            ok = Objects.deepEquals(actual, expected);
        }
        check(ok, description + (ok ? "" : " | returned=" + format(actual) + " | expected=" + format(expected)));
    }

    void rejects(Class<? extends Throwable> type, ThrowingRunnable action, String description) {
        try {
            action.run();
            check(false, description + " | no exception thrown");
        } catch (Throwable error) {
            boolean ok = type.isInstance(error);
            check(ok, description + (ok ? "" : " | unexpected " + error));
        }
    }

    void succeeds(ThrowingRunnable action, String description) {
        try {
            action.run();
            check(true, description);
        } catch (Throwable error) {
            check(false, description + " | " + error);
        }
    }

    int checks() {
        return checks;
    }

    int failures() {
        return failures;
    }

    void done() {
        System.out.println(suite + ": " + checks + " checks, " + failures + " failures");
        if (failures > 0) {
            throw new AssertionError(suite + ": " + failures + " failed / " + checks + " checks");
        }
    }

    static SQLite memory() throws SQLException {
        SQLite db = new SQLite(":memory:");
        db.tryConnect();
        return db;
    }

    /**
     * Opens the database a cross-database suite runs against.
     *
     * @param args the suite arguments: {@code postgres} selects PostgreSQL (settings from {@code -Dtests.pg.host},
     * {@code -Dtests.pg.port}, {@code -Dtests.pg.user}, {@code -Dtests.pg.password}, {@code -Dtests.pg.database}),
     * {@code mysql} selects MySQL ({@code -Dtests.mysql.host}, {@code .port}, {@code .user}, {@code .password},
     * {@code .database}; defaults localhost:3306, root, empty password, database {@code test}), anything else an
     * in-memory SQLite database
     * @return the connected database
     * @throws SQLException if the connection fails
     */
    static Database open(String[] args) throws SQLException {
        if (args.length > 0 && "mysql".equalsIgnoreCase(args[0])) {
            MySQL db = new MySQL(System.getProperty("tests.mysql.host", "localhost"),
                    Integer.getInteger("tests.mysql.port", 3306),
                    System.getProperty("tests.mysql.user", "root"),
                    System.getProperty("tests.mysql.password", ""),
                    System.getProperty("tests.mysql.database", "test"));
            db.tryConnect();
            return db;
        }
        if (isPostgres(args)) {
            PostgreSQL db = new PostgreSQL(System.getProperty("tests.pg.host", "localhost"),
                    Integer.getInteger("tests.pg.port", 5432),
                    System.getProperty("tests.pg.user", "postgres"),
                    System.getProperty("tests.pg.password", "postgres"),
                    System.getProperty("tests.pg.database", "chatgpt"));
            db.tryConnect();
            return db;
        }
        return memory();
    }

    static boolean isPostgres(String[] args) {
        return args.length > 0 && "postgres".equalsIgnoreCase(args[0]);
    }

    static boolean isMysql(String[] args) {
        return args.length > 0 && "mysql".equalsIgnoreCase(args[0]);
    }

    /**
     * Names the database a cross-database suite runs against.
     *
     * @param args the suite arguments (see {@link #open(String[])})
     * @return {@code postgres}, {@code mysql} or {@code sqlite}
     */
    static String target(String[] args) {
        return isPostgres(args) ? "postgres" : isMysql(args) ? "mysql" : "sqlite";
    }

    static File tempFile(String prefix, String suffix) throws IOException {
        File file = File.createTempFile(prefix + "-", suffix);
        file.deleteOnExit();
        return file;
    }

    static SQLite file(File file) throws SQLException {
        SQLite db = new SQLite(file);
        db.tryConnect();
        return db;
    }

    static void quietly(ThrowingRunnable action) {
        try {
            action.run();
        } catch (Exception ignored) {
            // cleanup must never hide the real test result
        }
    }

    private static boolean isDecimal(Number value) {
        return value instanceof Double || value instanceof Float;
    }

    private static String format(Object value) {
        return value != null && value.getClass().isArray()
                ? Arrays.deepToString(new Object[]{value}) : String.valueOf(value);
    }
}
