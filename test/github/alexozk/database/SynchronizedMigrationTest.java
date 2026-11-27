package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.migration.SeederUtil;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Migrations, seeds and database administration through {@link SynchronizedDatabase}, the wrapper that pools and
 * applications share between threads: every step must go through the wrapper (and its lock) and give the same result
 * as on the wrapped database.
 * <ul>
 * <li>every method SQLite, PostgreSQL or MySQL override is passed on by the wrapper;</li>
 * <li>the pending migration of {@code migrate()} is bound to the wrapper, and running it changes types (SQLite
 * rebuild), renames, adds columns, changes NOT NULL/UNIQUE/DEFAULT, drops indexed columns and removed indexes, keeping
 * the rows;</li>
 * <li>the rebuild and drop statements, sequences, seeds with explicit ids, {@code Migration.drop/recreate};</li>
 * <li>creating, dropping and connecting-or-creating databases, configuration ({@code setJsonConfig}, {@code setJdbc},
 * {@code setCon}, {@code getConnectProps}, {@code setDefaultDatabase});</li>
 * <li>a migration running while other threads write through the same wrapper.</li>
 * </ul>
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class SynchronizedMigrationTest {

    @Table("sm_parents")
    public static class Parent extends ModelSerial<Parent> {

        @Column("name") public String name;
    }

    @Table("sm_children")
    public static class Child extends ModelSerial<Child> {

        @Column(value = "parent_id", foreignKey = Parent.class) public Long parentId;
        @Column("label") public String label;
    }

    @Table("sm_items")
    public static class ItemV1 extends ModelSerial<ItemV1> {

        @Column(value = "code", index = true) public String code;
        @Column("qty") public Integer qty;
        @Column("note") public String note;
        @Column(value = "legacy", index = true) public String legacy;
        @Column(value = "tag", index = true) public String tag;
    }

    /** qty becomes text, note is renamed to remark, code becomes NOT NULL and UNIQUE, legacy is dropped, tag loses its index. */
    @Table("sm_items")
    public static class ItemV2 extends ModelSerial<ItemV2> {

        @Column(value = "code", index = true, notnull = true, unique = true) public String code;
        @Column(value = "qty", defaultValue = "'0'") public String qty;
        @Column(value = "remark", oldValue = "note") public String remark;
        @Column("tag") public String tag;
        @Column("added") public Integer added;
    }

    @Table("sm_busy")
    public static class BusyV1 extends ModelSerial<BusyV1> {

        @Column("name") public String name;
        @Column("amount") public Integer amount;
    }

    /** amount changes type while other threads keep writing. */
    @Table("sm_busy")
    public static class BusyV2 extends ModelSerial<BusyV2> {

        @Column("name") public String name;
        @Column("amount") public Long amount;
        @Column("extra") public String extra;
    }

    private static final String[] TABLES = {"sm_children", "sm_parents", "sm_items", "sm_items__migration", "sm_busy",
        "sm_busy__migration", "sm_other"};

    private final TestKit t;
    private final Database inner;
    private final SynchronizedDatabase sync;
    private final String target;
    private final String[] args;

    private SynchronizedMigrationTest(TestKit t, Database inner, String target, String[] args) {
        this.t = t;
        this.inner = inner;
        this.sync = new SynchronizedDatabase(inner);
        this.target = target;
        this.args = args;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("SynchronizedMigrationTest " + target);
        Database inner = TestKit.open(args);
        SynchronizedMigrationTest test = new SynchronizedMigrationTest(t, inner, target, args);
        try {
            test.cleanup();
            test.binding();
            test.evolution();
            test.delegatedStatements();
            test.dropAndRecreate();
            test.seedsAndSequences();
            test.databases();
            test.configuration();
            test.migrationWhileWriting();
        } finally {
            test.cleanup();
            inner.tryDisconnect();
        }
        t.done();
    }

    private void cleanup() {
        for (String table : TABLES) {
            TestKit.quietly(() -> inner.tryExecuteVoid("DROP TABLE IF EXISTS " + table + (sqlite() ? "" : " CASCADE")));
        }
    }

    private boolean sqlite() {
        return "sqlite".equals(target);
    }

    private boolean postgres() {
        return "postgres".equals(target);
    }

    private String l(String text) {
        return target + " " + text;
    }

    private github.alexozk.database.migration.Column column(String table, String name) throws Exception {
        for (github.alexozk.database.migration.Column column : inner.getColumns(table)) {
            if (column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    private JsonArray rows(String sql) throws Exception {
        return inner.tryExecuteAsJson(sql);
    }

    private static String text(JsonArray rows, int index, String column) {
        com.google.gson.JsonElement value = rows.get(index).getAsJsonObject().get(column);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }

    private void insertItem(String code, Integer qty, String note, String legacy, String tag) throws Exception {
        inner.tryExecuteUpdate("INSERT INTO sm_items (code, qty, note, legacy, tag, created, updated) VALUES (?, ?, ?, ?, ?, ?, ?)",
                code, qty, note, legacy, tag, new java.sql.Timestamp(0), new java.sql.Timestamp(0));
    }

    // ------------------------------------------------------------------ binding

    private void binding() throws Exception {
        github.alexozk.database.migration.Table pending = sync.migrate(ItemV1.class);
        t.check(pending != null && pending.getDatabase() == sync,
                l("migrate() through the wrapper returns a migration bound to the wrapper (its lock), not to the wrapped database"));
        github.alexozk.database.migration.Table byName = sync.table("sm_items");
        t.check(byName.getDatabase() == sync, l("table() through the wrapper is bound to the wrapper"));
        t.equal(sync.migrate(Model.class), null, l("migrate() of a class without @Table is null through the wrapper too"));
        if (sqlite()) {
            List<String> missing = new ArrayList<>();
            for (Class<?> driver : new Class<?>[]{SQLite.class, PostgreSQL.class, MySQL.class}) {
                for (java.lang.reflect.Method method : driver.getDeclaredMethods()) {
                    int modifiers = method.getModifiers();
                    if (java.lang.reflect.Modifier.isStatic(modifiers) || java.lang.reflect.Modifier.isPrivate(modifiers)
                            || method.isSynthetic()) {
                        continue;
                    }
                    try {
                        SynchronizedDatabase.class.getDeclaredMethod(method.getName(), method.getParameterTypes());
                    } catch (NoSuchMethodException notDelegated) {
                        missing.add(driver.getSimpleName() + "." + method.getName() + Arrays.toString(method.getParameterTypes()));
                    }
                }
            }
            t.check(missing.isEmpty(), l("every method a driver overrides is passed on by the wrapper (else the wrapper runs the"
                    + " generic version) | " + missing));
        }
    }

    // ------------------------------------------------------------------ one table evolving

    private void evolution() throws Exception {
        Migration.migrate(sync, ItemV1.class);
        t.check(inner.hasTable("sm_items"), l("Migration.migrate through the wrapper creates the table"));
        insertItem("A", 1, "first", "old", "x");
        insertItem("B", 22, "second", "old", "y");

        github.alexozk.database.migration.Table viaWrapper = sync.migrate(ItemV2.class);
        github.alexozk.database.migration.Table direct = inner.migrate(ItemV2.class);
        t.equal(String.valueOf(viaWrapper.getChangeTypeQueries()), String.valueOf(direct.getChangeTypeQueries()),
                l("the type change statements are the same through the wrapper"));
        t.equal(String.valueOf(viaWrapper.getChangeFlagsQueries()), String.valueOf(direct.getChangeFlagsQueries()),
                l("the NOT NULL/UNIQUE/DEFAULT statements are the same through the wrapper"));
        t.equal(String.valueOf(viaWrapper.getDropColumnsQueries()), String.valueOf(direct.getDropColumnsQueries()),
                l("the drop statements are the same through the wrapper"));
        t.equal(String.valueOf(viaWrapper.getDropRemovedIndexesQueries()), String.valueOf(direct.getDropRemovedIndexesQueries()),
                l("the removed index statements are the same through the wrapper"));

        Migration.migrate(sync, ItemV2.class);
        t.check(column("sm_items", "remark") != null && column("sm_items", "note") == null, l("the rename ran through the wrapper"));
        t.check(column("sm_items", "added") != null, l("the new column was added through the wrapper"));
        t.check(column("sm_items", "legacy") == null, l("the indexed column was dropped through the wrapper"));
        t.check(column("sm_items", "code").isNotnull() && column("sm_items", "code").isUnique(),
                l("NOT NULL and UNIQUE were applied through the wrapper"));
        t.check(!column("sm_items", "tag").getExistingIndexes().contains("index_sm_items_tag"),
                l("the index removed from the model was dropped through the wrapper"));
        t.equal(inner.migrate(ItemV2.class).getChangedColumns().length, 0, l("the type of qty changed through the wrapper"));
        JsonArray kept = rows("SELECT code, qty, remark FROM sm_items ORDER BY code");
        t.check(kept.size() == 2 && "22".equals(text(kept, 1, "qty")) && "second".equals(text(kept, 1, "remark")),
                l("the rows are kept through the wrapper | " + kept));
        inner.tryExecuteUpdate("INSERT INTO sm_items (code, created, updated) VALUES ('C', ?, ?)", new java.sql.Timestamp(0),
                new java.sql.Timestamp(0));
        t.equal(text(rows("SELECT qty FROM sm_items WHERE code = 'C'"), 0, "qty"), "0", l("the new DEFAULT applies"));
        t.check(fails(() -> inner.tryExecuteUpdate("INSERT INTO sm_items (code, created, updated) VALUES ('C', ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0))), l("the new UNIQUE is enforced"));
        if (sqlite()) {
            t.check(!inner.hasTable("sm_items__migration"), l("the SQLite rebuild through the wrapper leaves no temporary table"));
            t.equal(rows("PRAGMA foreign_keys").get(0).getAsJsonObject().get("foreign_keys").getAsInt(), 1,
                    l("foreign keys are enforced again after a rebuild through the wrapper"));
        }
        github.alexozk.database.migration.Table again = sync.migrate(ItemV2.class);
        t.check(again.getChangedColumns().length == 0 && again.getChangedFlagColumns().length == 0
                && again.getDropColumnsQueries().isEmpty() && again.getRemovedIndexes().isEmpty(),
                l("migrating again through the wrapper finds nothing to do"));
    }

    // ------------------------------------------------------------------ the statements the wrapper passes on

    private void delegatedStatements() throws Exception {
        TestKit.quietly(() -> inner.tryExecuteVoid("DROP TABLE IF EXISTS sm_items"));
        Migration.migrate(inner, ItemV1.class);
        insertItem("A", 1, "n", "l", "t");
        github.alexozk.database.migration.Table table = inner.migrate(ItemV2.class);
        github.alexozk.database.migration.Column[] types = table.getChangedColumns();
        github.alexozk.database.migration.Column[] flags = table.getChangedFlagColumns();
        github.alexozk.database.migration.Column[] dropped = table.getDeletedColumns();
        if (sqlite()) {
            t.equal(sync.getRebuildTableQueries(table, types), inner.getRebuildTableQueries(table, types),
                    l("getRebuildTableQueries through the wrapper"));
            t.equal(sync.getRebuildFlagsQueries(table, flags), inner.getRebuildFlagsQueries(table, flags),
                    l("getRebuildFlagsQueries through the wrapper"));
        } else {
            t.check(rejectsLikeInner(() -> sync.getRebuildTableQueries(table, types), () -> inner.getRebuildTableQueries(table, types)),
                    l("getRebuildTableQueries through the wrapper behaves like the wrapped database"));
            t.check(rejectsLikeInner(() -> sync.getRebuildFlagsQueries(table, flags), () -> inner.getRebuildFlagsQueries(table, flags)),
                    l("getRebuildFlagsQueries through the wrapper behaves like the wrapped database"));
        }
        t.equal(sync.getDropColumnsQueries(table, dropped), inner.getDropColumnsQueries(table, dropped),
                l("getDropColumnsQueries through the wrapper"));
    }

    private interface Call {

        Object run() throws Exception;
    }

    /** Both calls return the same value, or both throw the same kind of exception. */
    private static boolean rejectsLikeInner(Call wrapper, Call direct) {
        Object a;
        Object b;
        try {
            a = wrapper.run();
        } catch (Exception error) {
            a = error.getClass();
        }
        try {
            b = direct.run();
        } catch (Exception error) {
            b = error.getClass();
        }
        return String.valueOf(a).equals(String.valueOf(b));
    }

    private boolean fails(TestKit.ThrowingRunnable action) {
        try {
            action.run();
            return false;
        } catch (Exception error) {
            return true;
        }
    }

    // ------------------------------------------------------------------ drop and recreate

    private void dropAndRecreate() throws Exception {
        Migration.migrate(sync, Child.class, Parent.class);
        inner.tryExecuteUpdate("INSERT INTO sm_parents (id, name, created, updated) VALUES (1, 'p', ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0));
        inner.tryExecuteUpdate("INSERT INTO sm_children (parent_id, label, created, updated) VALUES (1, 'c', ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0));
        t.check(!fails(() -> Migration.recreate(sync, Parent.class, Child.class)),
                l("Migration.recreate through the wrapper works with a parent listed first"));
        t.check(inner.hasTable("sm_parents") && inner.hasTable("sm_children") && rows("SELECT id FROM sm_parents").size() == 0,
                l("the tables are recreated empty"));
        t.check(!fails(() -> Migration.drop(sync, Parent.class, Child.class)), l("Migration.drop through the wrapper"));
        t.check(!inner.hasTable("sm_parents") && !inner.hasTable("sm_children"), l("both tables are dropped"));
    }

    // ------------------------------------------------------------------ seeds and sequences

    private void seedsAndSequences() throws Exception {
        Migration.migrate(sync, Parent.class, Child.class);
        List<Class<? extends Model>> models = Arrays.asList(Child.class, Parent.class);
        JsonObject seed = JsonParser.parseString("{\"sm_children\":[{\"parent_id\":40,\"label\":\"c\"}],"
                + "\"sm_parents\":[{\"id\":40,\"name\":\"forty\"}]}").getAsJsonObject();
        t.check(SeederUtil.json(sync, models, seed), l("SeederUtil.json through the wrapper"));
        t.equal(rows("SELECT id FROM sm_children WHERE parent_id = 40").size(), 1, l("the seeded child points at the seeded id"));
        Parent next = new Parent();
        next.setDatabase(sync);
        next.name = "next";
        next.tryInsert();
        t.check(next.getId() != null && next.getId() > 40, l("after a seed through the wrapper the next id comes after the seeded one | " + next.getId()));
        inner.tryExecuteUpdate("INSERT INTO sm_parents (id, name, created, updated) VALUES (90, 'manual', ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0));
        sync.syncSequence("sm_parents", "id");
        Parent after = new Parent();
        after.setDatabase(sync);
        after.name = "after";
        after.tryInsert();
        t.check(after.getId() != null && after.getId() > 90, l("syncSequence through the wrapper moves the sequence | " + after.getId()));
        if (!"mysql".equals(target)) {
            Long peek = sync.getNextSequecialId("sm_parents", "id");
            t.check(peek != null && peek > after.getId(), l("getNextSequecialId through the wrapper | " + peek));
            Long reserved = sync.getNextSequecialIdAndIncrement("sm_parents", "id");
            t.check(reserved != null && reserved >= peek, l("getNextSequecialIdAndIncrement through the wrapper | " + reserved));
        }
    }

    // ------------------------------------------------------------------ databases

    private void databases() throws Exception {
        if (sqlite()) {
            java.io.File file = TestKit.tempFile("sm-drop", ".db");
            SQLite fileDb = TestKit.file(file);
            fileDb.tryExecuteVoid("CREATE TABLE x (id INTEGER)");
            fileDb.tryDisconnect();
            SynchronizedDatabase wrapped = new SynchronizedDatabase(new SQLite(file));
            t.check(!wrapped.tryCreateDatabase("ignored"), l("tryCreateDatabase through the wrapper answers like SQLite (false)"));
            boolean dropped;
            try {
                dropped = wrapped.tryDropDatabase();
            } catch (Exception error) {
                dropped = false;
            }
            t.check(dropped && !file.exists(), l("tryDropDatabase() through the wrapper deletes the file, as SQLite does"));
            return;
        }
        String name = "sm_tmp_" + Long.toHexString(System.nanoTime());
        t.check(sync.tryCreateDatabase(name), l("tryCreateDatabase through the wrapper"));
        t.check(Arrays.asList(sync.getDatabases()).contains(name), l("the database created through the wrapper is listed"));
        t.check(sync.tryDropDatabase(name), l("tryDropDatabase(name) through the wrapper"));
        t.check(!Arrays.asList(sync.getDatabases()).contains(name), l("the database is gone"));

        String fresh = "sm_auto_" + Long.toHexString(System.nanoTime());
        Database missing = postgres()
                ? new PostgreSQL(System.getProperty("tests.pg.host", "localhost"), Integer.getInteger("tests.pg.port", 5432),
                        System.getProperty("tests.pg.user", "postgres"), System.getProperty("tests.pg.password", "postgres"), fresh)
                : new MySQL(System.getProperty("tests.mysql.host", "localhost"), Integer.getInteger("tests.mysql.port", 3306),
                        System.getProperty("tests.mysql.user", "root"), System.getProperty("tests.mysql.password", ""), fresh);
        SynchronizedDatabase wrapped = new SynchronizedDatabase(missing);
        try {
            wrapped.tryConnectOrCreateDatabase();
            t.check(wrapped.isConnected() && missing.isConnected(), l("tryConnectOrCreateDatabase through the wrapper creates and connects"));
        } catch (Exception error) {
            t.check(false, l("tryConnectOrCreateDatabase through the wrapper | " + error));
        } finally {
            TestKit.quietly(wrapped::tryDisconnect);
            TestKit.quietly(() -> sync.tryDropDatabase(fresh));
        }
    }

    // ------------------------------------------------------------------ configuration

    private void configuration() throws Exception {
        Database spare = TestKit.memory();
        SynchronizedDatabase wrapped = new SynchronizedDatabase(spare);
        JsonObject config = JsonParser.parseString("{\"jdbc\":\"" + SQLite.JDBC + "\",\"host\":\"h\",\"port\":7,\"user\":\"u\","
                + "\"password\":\"p\",\"database\":\":memory:\"}").getAsJsonObject();
        wrapped.setJsonConfig(config);
        t.check("h".equals(spare.getHost()) && spare.getPort() == 7 && "u".equals(spare.getUser())
                && "h".equals(wrapped.getHost()), l("setJsonConfig through the wrapper configures the wrapped database"));
        wrapped.setJdbc(SQLite.JDBC);
        t.equal(spare.getJdbc(), SQLite.JDBC, l("setJdbc through the wrapper"));

        SQLite other = TestKit.memory();
        try {
            other.tryExecuteVoid("CREATE TABLE sm_other (x INTEGER)");
            java.sql.Connection original = spare.getConnection();
            wrapped.setCon(other.getConnection());
            t.check(spare.getConnection() == other.getConnection() && wrapped.hasTable("sm_other"),
                    l("setCon through the wrapper replaces the wrapped connection"));
            wrapped.setCon(original);

            Properties fromWrapper = new Properties();
            Properties fromInner = new Properties();
            sync.getConnectProps("jdbc:test", fromWrapper);
            inner.getConnectProps("jdbc:test", fromInner);
            t.equal(fromWrapper, fromInner, l("getConnectProps through the wrapper adds the wrapped database's properties"));

            wrapped.setDefaultDatabase(other);
            t.check(wrapped.getDefaultDatabase() == other && wrapped.hasTable("sm_other"),
                    l("setDefaultDatabase makes the wrapper use the new database"));
        } finally {
            other.tryDisconnect();
            spare.tryDisconnect();
        }
    }

    // ------------------------------------------------------------------ migration while writing

    private void migrationWhileWriting() throws Exception {
        Migration.migrate(sync, BusyV1.class);
        int writers = 4;
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicInteger written = new AtomicInteger();
        List<String> errors = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        for (int w = 0; w < writers; w++) {
            int writer = w;
            pool.submit(() -> {
                int i = 0;
                while (running.get() && i < 400) {
                    try {
                        int n = i++;
                        sync.executeTransaction(db -> db.tryExecuteUpdate(
                                "INSERT INTO sm_busy (name, amount, created, updated) VALUES (?, ?, ?, ?)",
                                "w" + writer + "-" + n, n, new java.sql.Timestamp(0), new java.sql.Timestamp(0)));
                        written.incrementAndGet();
                    } catch (Exception error) {
                        errors.add(String.valueOf(TypeRoundTripTest.rootCause(error)));
                    }
                }
            });
        }
        List<String> migrationErrors = new ArrayList<>();
        try {
            Thread.sleep(50);
            Migration.migrate(sync, BusyV2.class);
        } catch (Exception error) {
            migrationErrors.add(String.valueOf(TypeRoundTripTest.rootCause(error)));
        } finally {
            Thread.sleep(50);
            running.set(false);
            pool.shutdown();
            pool.awaitTermination(60, TimeUnit.SECONDS);
        }
        t.check(migrationErrors.isEmpty(), l("a migration through the wrapper runs while other threads write | " + migrationErrors));
        t.check(errors.isEmpty(), l("the writers sharing the wrapper see no error during the migration | "
                + errors.subList(0, Math.min(3, errors.size()))));
        t.equal(rows("SELECT COUNT(*) AS c FROM sm_busy").get(0).getAsJsonObject().get("c").getAsLong(), (long) written.get(),
                l("every committed row survives the migration"));
        t.check(column("sm_busy", "extra") != null && inner.migrate(BusyV2.class).getChangedColumns().length == 0,
                l("the migration finished: new column and new type"));
    }
}
