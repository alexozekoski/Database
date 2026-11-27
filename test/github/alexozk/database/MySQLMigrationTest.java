package github.alexozk.database;

/**
 * The shared migration lifecycle ({@link MigrationLifecycleTest}) on MySQL, with the connection settings of
 * {@link TestKit#open(String[])} ({@code -Dtests.mysql.host}, {@code .port}, {@code .user}, {@code .password},
 * {@code .database}).
 */
public final class MySQLMigrationTest {

    public static void main(String[] args) throws Exception {
        Database db = TestKit.open(new String[]{"mysql"});
        try {
            db.tryExecuteVoid("DROP TABLE IF EXISTS migration_lifecycle_records");
            MigrationLifecycleTest.run(db);
        } finally {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS migration_lifecycle_records"));
            db.tryDisconnect();
        }
    }
}
