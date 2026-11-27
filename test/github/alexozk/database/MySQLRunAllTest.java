package github.alexozk.database;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;

/**
 * Runs the MySQL suites of {@link RunAllTest} without any VM option, against a MySQL started with Docker:
 *
 * <pre>
 * docker run -d --name ujdbc-mysql -p 33306:3306 -e MYSQL_ROOT_PASSWORD=root mysql:8.4
 * </pre>
 *
 * <p>The database ({@code test} by default) is created when it does not exist.</p>
 *
 * <p>In NetBeans open this file and use <b>Run File</b>. Every check is printed and also written to
 * {@code build/mysql-tests/runall-mysql.txt}. The {@code -Dtests.mysql.*} properties still override the defaults
 * (localhost:33306, root/root, database {@code test}); arguments are passed to {@link RunAllTest} instead of
 * {@code -v mysql}.</p>
 */
public final class MySQLRunAllTest {

    public static void main(String[] args) throws Exception {
        defaultProperty("tests.mysql", "true");
        defaultProperty("tests.mysql.host", "localhost");
        defaultProperty("tests.mysql.port", "33306");
        defaultProperty("tests.mysql.user", "root");
        defaultProperty("tests.mysql.password", "root");
        defaultProperty("tests.mysql.database", "test");
        File folder = new File("build/mysql-tests");
        folder.mkdirs();
        FileOutputStream file = new FileOutputStream(new File(folder, "runall-mysql.txt"));
        PrintStream console = System.out;
        OutputStream both = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                console.write(b);
                file.write(b);
            }

            @Override
            public void write(byte[] bytes, int offset, int length) throws IOException {
                console.write(bytes, offset, length);
                file.write(bytes, offset, length);
            }

            @Override
            public void flush() throws IOException {
                console.flush();
                file.flush();
            }
        };
        System.setOut(new PrintStream(both, true, "UTF-8"));
        createDatabase();
        RunAllTest.main(args.length == 0 ? new String[]{"-v", "mysql"} : args);
    }

    private static void createDatabase() {
        String database = System.getProperty("tests.mysql.database");
        MySQL admin = new MySQL(System.getProperty("tests.mysql.host"), Integer.getInteger("tests.mysql.port"),
                System.getProperty("tests.mysql.user"), System.getProperty("tests.mysql.password"), "mysql");
        try {
            admin.tryConnect();
            admin.tryExecuteVoid("CREATE DATABASE IF NOT EXISTS `" + database.replace("`", "``") + "`");
            System.out.println("MySQL " + admin.tryExecuteAsJson("SELECT VERSION() AS v").get(0).getAsJsonObject()
                    .get("v").getAsString() + " - database " + database);
        } catch (Exception error) {
            System.out.println("Could not prepare database " + database + ": " + error);
        } finally {
            admin.disconnect();
        }
    }

    private static void defaultProperty(String name, String value) {
        if (System.getProperty(name) == null) {
            System.setProperty(name, value);
        }
    }
}
