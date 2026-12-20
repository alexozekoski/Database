package github.alexozk.database;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Runs every test suite of the project and prints one line per suite:
 *
 * <pre>
 * [ 3/88] github.alexozk.database.DatabaseApiTest ......................... PASS    0.4 s
 * </pre>
 *
 * <p>
 * The suites are framework-free classes with a {@code main} method. Each one
 * runs in this JVM with its console output captured; the output is shown only
 * when the suite fails (or always with {@code -v}). PostgreSQL suites are
 * reported as SKIP when the server is not reachable.</p>
 *
 * <pre>
 * java -cp "build/classes:build/test/classes:lib/*" github.alexozk.database.RunAllTest [-v] [name-filter ...]
 *
 *   -v               print the full output of every suite
 *   name-filter      run only suites whose class name contains the text (case-insensitive)
 *   -Dtests.pg.host  PostgreSQL host used for the availability check (default localhost)
 *   -Dtests.pg.port  PostgreSQL port used for the availability check (default 5432)
 *   -Dtests.pg.user / -Dtests.pg.password / -Dtests.pg.database
 *                    credentials of the cross-database suites (default postgres / postgres / chatgpt)
 *   -Dtests.seed     random seed of QueryDifferentialTest (default 20261111)
 *   -Dtests.mysql=true  also run the MySQL suites (-Dtests.mysql.host/.port/.user/.password/.database,
 *                    default localhost:3306, root, empty password, database test)
 *   -Dtests.timeout  per-suite timeout in seconds (default 180)
 * </pre>
 *
 * <p>
 * Exit code is 0 when no suite failed and 1 otherwise.</p>
 */
public final class RunAllTest {

    private static final int NAME_WIDTH = 64;
    private static final int MAX_FAILURE_LINES = 30;
    private static final Pattern CHECK_LINE = Pattern.compile("^(PASS|FAIL) \\[?\\d+");
    private static final Pattern ASSERTION_TOTAL = Pattern.compile("^PASS: (\\d+) assertions");

    private enum Status {
        PASS, FAIL, SKIP
    }

    private static final class Suite {

        final String className;
        final String[] args;
        final boolean postgres;
        final String label;

        Suite(String simpleName, boolean postgres, String... args) {
            this.className = RunAllTest.class.getPackage().getName() + "." + simpleName;
            this.args = args;
            this.postgres = postgres;
            this.label = className + (args.length == 0 ? "" : " " + String.join(" ", args));
        }
    }

    private static final class Result {

        Status status;
        double seconds;
        int checks;
        String output = "";
        String reason = "";
    }

    /**
     * Every suite in execution order: fast unit suites first, stress next, external databases and known bugs last.
     * Suites are looked up by name, so a missing class is reported as SKIP instead of breaking the build.
     */
    private static List<Suite> suites() {
        return Arrays.asList(
                new Suite("DialectTest", false),
                new Suite("ClauseRenderingTest", false),
                new Suite("DatabaseApiTest", false),
                new Suite("SQLiteIntegrationTest", false),
                new Suite("SQLiteMigrationTest", false),
                new Suite("MigrationSchemaTest", false),
                new Suite("SqlInjectionTest", false),
                new Suite("ModelCrudTest", false),
                new Suite("ModelJsonCastTest", false),
                new Suite("ModelListenerTest", false),
                new Suite("QueryModelJsonTest", false),
                new Suite("ValidationTest", false),
                new Suite("TransactionTest", false),
                new Suite("PoolDatabaseTest", false),
                new Suite("ConcurrencyStressTest", false),
                new Suite("QueryDifferentialTest", false),
                new Suite("TypeRoundTripTest", false),
                new Suite("ModelBehaviourTest", false),
                new Suite("SchemaAndExportTest", false),
                new Suite("ConnectionRobustnessTest", false),
                new Suite("MigrationTypeChangeTest", false),
                new Suite("SqlInjectionFuzzTest", false),
                new Suite("ModelEdgeTest", false),
                new Suite("ValidationEdgeTest", false),
                new Suite("QueryExtrasTest", false),
                new Suite("MigrationApiTest", false),
                new Suite("DatabaseWrapperTest", false),
                new Suite("MigrationScenarioTest", false),
                new Suite("MigrationFlagsTest", false),
                new Suite("GeneralAreasTest", false),
                new Suite("HelpersAndConversionsTest", false),
                new Suite("SynchronizedMigrationTest", false),
                new Suite("MaliciousInputTest", false),
                new Suite("BruteForceTest", false),
                new Suite("NestedModelTest", false),
                new Suite("ConnectionListTest", false),
                new Suite("PoolReleaseTest", false),
                new Suite("ReconnectCounterTest", false),
                new Suite("SecurityAuditTest", false),
                new Suite("PostgreSQLIntegrationTest", true),
                new Suite("PostgreSQLMigrationTest", true),
                new Suite("SqlInjectionTest", true, "postgres"),
                new Suite("QueryDifferentialTest", true, "postgres"),
                new Suite("TypeRoundTripTest", true, "postgres"),
                new Suite("ModelBehaviourTest", true, "postgres"),
                new Suite("SchemaAndExportTest", true, "postgres"),
                new Suite("ConnectionRobustnessTest", true, "postgres"),
                new Suite("MigrationTypeChangeTest", true, "postgres"),
                new Suite("SqlInjectionFuzzTest", true, "postgres"),
                new Suite("ModelEdgeTest", true, "postgres"),
                new Suite("QueryExtrasTest", true, "postgres"),
                new Suite("MigrationApiTest", true, "postgres"),
                new Suite("DatabaseWrapperTest", true, "postgres"),
                new Suite("MigrationScenarioTest", true, "postgres"),
                new Suite("MigrationFlagsTest", true, "postgres"),
                new Suite("GeneralAreasTest", true, "postgres"),
                new Suite("SynchronizedMigrationTest", true, "postgres"),
                new Suite("MaliciousInputTest", true, "postgres"),
                new Suite("BruteForceTest", true, "postgres"),
                new Suite("NestedModelTest", true, "postgres"),
                new Suite("ConnectionListTest", true, "postgres"),
                new Suite("PoolReleaseTest", true, "postgres"),
                new Suite("ReconnectCounterTest", true, "postgres"),
                new Suite("SecurityAuditTest", true, "postgres"),
                new Suite("MySQLMigrationTest", false, "mysql"),
                new Suite("QueryDifferentialTest", false, "mysql"),
                new Suite("TypeRoundTripTest", false, "mysql"),
                new Suite("ModelBehaviourTest", false, "mysql"),
                new Suite("SchemaAndExportTest", false, "mysql"),
                new Suite("ConnectionRobustnessTest", false, "mysql"),
                new Suite("MigrationTypeChangeTest", false, "mysql"),
                new Suite("SqlInjectionFuzzTest", false, "mysql"),
                new Suite("ModelEdgeTest", false, "mysql"),
                new Suite("QueryExtrasTest", false, "mysql"),
                new Suite("MigrationApiTest", false, "mysql"),
                new Suite("DatabaseWrapperTest", false, "mysql"),
                new Suite("MigrationScenarioTest", false, "mysql"),
                new Suite("MigrationFlagsTest", false, "mysql"),
                new Suite("GeneralAreasTest", false, "mysql"),
                new Suite("SynchronizedMigrationTest", false, "mysql"),
                new Suite("MaliciousInputTest", false, "mysql"),
                new Suite("BruteForceTest", false, "mysql"),
                new Suite("NestedModelTest", false, "mysql"),
                new Suite("ConnectionListTest", false, "mysql"),
                new Suite("PoolReleaseTest", false, "mysql"),
                new Suite("ReconnectCounterTest", false, "mysql"),
                new Suite("SecurityAuditTest", false, "mysql"),
                new Suite("KnownBugsTest", false));
    }

    public static void main(String[] args) {
        boolean verbose = false;
        List<String> filters = new ArrayList<>();
        for (String arg : args) {
            if ("-v".equals(arg) || "--verbose".equals(arg)) {
                verbose = true;
            } else {
                filters.add(arg.toLowerCase(Locale.ROOT));
            }
        }
        List<Suite> selected = new ArrayList<>();
        for (Suite suite : suites()) {
            if (filters.isEmpty() || filters.stream().anyMatch(f -> suite.label.toLowerCase(Locale.ROOT).contains(f))) {
                selected.add(suite);
            }
        }
        if (selected.isEmpty()) {
            System.out.println("No suite matches " + filters);
            System.exit(1);
        }

        String pgHost = System.getProperty("tests.pg.host", "localhost");
        int pgPort = Integer.getInteger("tests.pg.port", 5432);
        long timeout = Long.getLong("tests.timeout", 180L);
        Boolean postgresUp = null;
        LogDatabase.disable();

        PrintStream console = System.out;
        console.println("UniversalJDBC test suite - Java " + System.getProperty("java.version")
                + " - " + selected.size() + " suites");
        console.println(repeat('-', NAME_WIDTH + 24));
        int pass = 0;
        int fail = 0;
        int skip = 0;
        int checks = 0;
        long started = System.nanoTime();
        String counterFormat = "[%" + String.valueOf(selected.size()).length() + "d/%d] ";
        for (int i = 0; i < selected.size(); i++) {
            Suite suite = selected.get(i);
            Result result;
            Class<?> type = load(suite.className);
            if (type == null) {
                result = skipped("class not found on the classpath");
            } else if (Arrays.asList(suite.args).contains("mysql")) {
                if (!Boolean.getBoolean("tests.mysql")) {
                    result = skipped("MySQL suites are opt-in: add -Dtests.mysql=true");
                } else {
                    String host = System.getProperty("tests.mysql.host", "localhost");
                    int port = Integer.getInteger("tests.mysql.port", 3306);
                    result = reachable(host, port) ? run(type, suite, timeout)
                            : skipped("MySQL not reachable on " + host + ":" + port);
                }
            } else if (suite.postgres) {
                if (postgresUp == null) {
                    postgresUp = reachable(pgHost, pgPort);
                }
                result = postgresUp ? run(type, suite, timeout) : skipped("PostgreSQL not reachable on " + pgHost + ":" + pgPort);
            } else {
                result = run(type, suite, timeout);
            }
            checks += result.checks;
            switch (result.status) {
                case PASS:
                    pass++;
                    break;
                case FAIL:
                    fail++;
                    break;
                default:
                    skip++;
            }
            console.println(String.format(counterFormat, i + 1, selected.size()) + dotted(suite.label) + " "
                    + result.status + String.format(Locale.ROOT, "%7.1f s", result.seconds)
                    + (result.reason.isEmpty() ? "" : "  (" + result.reason + ")"));
            if (verbose) {
                indent(console, result.output, Integer.MAX_VALUE);
            } else if (result.status == Status.FAIL) {
                indent(console, failureDetails(result.output), MAX_FAILURE_LINES);
            }
        }
        double total = (System.nanoTime() - started) / 1e9;
        console.println(repeat('-', NAME_WIDTH + 24));
        console.println(String.format(Locale.ROOT, "Suites: %d | PASS: %d | FAIL: %d | SKIP: %d | Checks: %d | Time: %.1f s",
                selected.size(), pass, fail, skip, checks, total));
        console.println(fail == 0 ? "RESULT: SUCCESS" : "RESULT: FAILURE");
        System.exit(fail == 0 ? 0 : 1);
    }

    private static Class<?> load(String className) {
        try {
            return Class.forName(className);
        } catch (ClassNotFoundException missing) {
            return null;
        }
    }

    private static Result run(Class<?> type, Suite suite, long timeoutSeconds) {
        Result result = new Result();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        PrintStream capture = new PrintStream(buffer, true, StandardCharsets.UTF_8);
        PrintStream out = System.out;
        PrintStream err = System.err;
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "suite-" + type.getSimpleName());
            thread.setDaemon(true);
            return thread;
        });
        long start = System.nanoTime();
        System.setOut(capture);
        System.setErr(capture);
        try {
            Method main = type.getMethod("main", String[].class);
            Future<?> future = executor.submit(() -> {
                main.invoke(null, (Object) suite.args.clone());
                return null;
            });
            future.get(timeoutSeconds, TimeUnit.SECONDS);
            result.status = Status.PASS;
        } catch (TimeoutException timeout) {
            result.status = Status.FAIL;
            result.reason = "timeout after " + timeoutSeconds + " s";
        } catch (Throwable error) {
            Throwable cause = unwrap(error);
            result.status = Status.FAIL;
            capture.println(">>> " + cause);
            for (StackTraceElement element : cause.getStackTrace()) {
                if (element.getClassName().startsWith("github.alexozk")
                        && !element.getClassName().startsWith(RunAllTest.class.getName())) {
                    capture.println("        at " + element);
                }
            }
        } finally {
            result.seconds = (System.nanoTime() - start) / 1e9;
            System.setOut(out);
            System.setErr(err);
            executor.shutdownNow();
        }
        result.output = buffer.toString(StandardCharsets.UTF_8);
        result.checks = countChecks(result.output);
        return result;
    }

    private static Result skipped(String reason) {
        Result result = new Result();
        result.status = Status.SKIP;
        result.reason = reason;
        return result;
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof java.util.concurrent.ExecutionException || current instanceof InvocationTargetException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static boolean reachable(String host, int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 500);
            return true;
        } catch (Exception unreachable) {
            return false;
        }
    }

    private static int countChecks(String output) {
        int total = 0;
        for (String line : output.split("\\R")) {
            Matcher assertions = ASSERTION_TOTAL.matcher(line);
            if (assertions.find()) {
                total += Integer.parseInt(assertions.group(1));
            } else if (CHECK_LINE.matcher(line).find()) {
                total++;
            }
        }
        return total;
    }

    private static String failureDetails(String output) {
        StringBuilder details = new StringBuilder();
        for (String line : output.split("\\R")) {
            if (line.startsWith("FAIL") || line.startsWith(">>>") || line.startsWith("        at ")) {
                details.append(line).append('\n');
            }
        }
        return details.length() == 0 ? output : details.toString();
    }

    private static void indent(PrintStream console, String text, int maxLines) {
        String[] lines = text.split("\\R");
        int shown = 0;
        for (String line : lines) {
            if (line.isEmpty()) {
                continue;
            }
            if (shown++ == maxLines) {
                console.println("        ... (" + (lines.length - maxLines) + " more lines, run with -v)");
                return;
            }
            console.println("        " + line);
        }
    }

    private static String dotted(String label) {
        int dots = Math.max(3, NAME_WIDTH - label.length() - 1);
        return label + " " + repeat('.', dots);
    }

    private static String repeat(char c, int times) {
        char[] chars = new char[times];
        Arrays.fill(chars, c);
        return new String(chars);
    }
}
