package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.sql.Timestamp;
import java.util.Arrays;

/**
 * Schema portability and SQL export on a real database: reserved words and camelCase identifiers through the whole
 * model lifecycle, migrations that are idempotent and preserve data while columns are added, the hand-built table
 * example of the README, and {@code getAsInsertSql()} backups that must restore the same data.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class SchemaAndExportTest {

    /** Table and column names that are SQL keywords or need case-preserving quotes. */
    @Table("order")
    public static class Reserved extends ModelSerial<Reserved> {

        @Column("user") public String user;
        @Column(value = "group", index = true) public Integer group;
        @Column("select") public Boolean select;
        @Column("displayName") public String displayName;
    }

    @Table("evo_items")
    public static class EvoV1 extends ModelSerial<EvoV1> {

        @Column("name") public String name;
    }

    @Table("evo_items")
    public static class EvoV2 extends ModelSerial<EvoV2> {

        @Column("name") public String name;
        @Column("age") public Integer age;
        @Column(value = "status", defaultValue = "'new'") public String status;
        @Column(value = "notes", text = true) public String notes;
    }

    private final TestKit t;
    private final Database db;
    private final String target;
    private final boolean postgres;
    private final boolean mysql;

    private SchemaAndExportTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.postgres = "postgres".equals(target);
        this.mysql = "mysql".equals(target);
        this.target = target;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("SchemaAndExportTest " + target);
        Database db = TestKit.open(args);
        SchemaAndExportTest test = new SchemaAndExportTest(t, db, target);
        try {
            test.reservedIdentifiers();
            test.idempotentMigration();
            test.evolution();
            test.readmeHandBuiltTable();
            test.exportRoundTrip();
        } finally {
            TestKit.quietly(() -> Migration.drop(db, Reserved.class, EvoV2.class, TypeRoundTripTest.Types.class));
            for (String table : new String[]{"products", "exp_src", "exp_dst"}) {
                TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS " + table));
            }
            db.tryDisconnect();
        }
        t.done();
    }

    private String l(String text) {
        return target + " " + text;
    }

    private void step(String label, TestKit.ThrowingRunnable action) {
        t.succeeds(action, l(label));
    }

    // ------------------------------------------------------------------ reserved words / camelCase

    private void reservedIdentifiers() throws Exception {
        TestKit.quietly(() -> Migration.drop(db, Reserved.class));
        step("migrate a model named \"order\" with columns user/group/select/displayName",
                () -> Migration.migrate(db, Reserved.class));
        step("migrating the same model again is a no-op", () -> Migration.migrate(db, Reserved.class));
        github.alexozk.database.migration.Table pending = db.migrate(Reserved.class);
        t.check(pending.getAlterColumnsQuery() == null && pending.getDropColumnsQuery() == null
                && pending.getRenameColumnsQuery() == null && pending.getIndexColumnsQuery() == null,
                l("no pending migration SQL for keyword/camelCase identifiers | alter=" + pending.getAlterColumnsQuery()
                        + " drop=" + pending.getDropColumnsQuery() + " index=" + pending.getIndexColumnsQuery()));

        Reserved row = new Reserved();
        row.setDatabase(db);
        row.user = "ana";
        row.group = 7;
        row.select = true;
        row.displayName = "Ana Paula";
        step("insert into keyword table", row::tryInsert);
        step("update keyword columns", () -> {
            row.group = 8;
            row.tryUpdate();
        });
        try {
            ModelList<Reserved> found = db.query(Reserved.class).where("group", 8).where("select", true)
                    .where("displayName", "Ana Paula").orderByDesc("group").tryGet();
            t.equal(found.size(), 1, l("filter and order by keyword/camelCase columns"));
            t.equal(found.isEmpty() ? null : found.get(0).user, "ana", l("keyword column value is read back"));
        } catch (Exception error) {
            t.check(false, l("filter and order by keyword/camelCase columns | " + error));
        }
        step("count with keyword columns", () -> t.equal(db.query(Reserved.class).groupBy("group").tryCount(), 1L,
                l("GROUP BY keyword column")));
        step("delete from keyword table", row::tryDelete);
        step("drop keyword table", () -> Migration.drop(db, Reserved.class));
    }

    // ------------------------------------------------------------------ idempotent migration of every type

    private void idempotentMigration() throws Exception {
        TestKit.quietly(() -> Migration.drop(db, TypeRoundTripTest.Types.class));
        Migration.migrate(db, TypeRoundTripTest.Types.class);
        github.alexozk.database.migration.Table pending = db.migrate(TypeRoundTripTest.Types.class);
        t.check(pending.getNonExistentColumns().length == 0, l("every column of the all-types model is detected"
                + " as existing | missing=" + names(pending.getNonExistentColumns())));
        t.check(pending.getDeletedColumns().length == 0, l("no column of the all-types model is reported as"
                + " deleted | deleted=" + names(pending.getDeletedColumns())));
        step("migrating the all-types model twice works", () -> Migration.migrate(db, TypeRoundTripTest.Types.class));
    }

    private static String names(github.alexozk.database.migration.Column[] columns) {
        StringBuilder sb = new StringBuilder("[");
        for (github.alexozk.database.migration.Column column : columns) {
            sb.append(sb.length() > 1 ? ", " : "").append(column.getName());
        }
        return sb.append("]").toString();
    }

    // ------------------------------------------------------------------ evolution with data

    private void evolution() throws Exception {
        TestKit.quietly(() -> Migration.drop(db, EvoV2.class));
        Migration.migrate(db, EvoV1.class);
        for (String name : new String[]{"first", "second", "O'Brien"}) {
            EvoV1 item = new EvoV1();
            item.setDatabase(db);
            item.name = name;
            item.tryInsert();
        }
        step("add three columns to a table with rows", () -> Migration.migrate(db, true, false, EvoV2.class));
        ModelList<EvoV2> items = db.query(EvoV2.class).orderByAsc("id").tryGet();
        t.equal(items.getColumnAsList(String.class, "name"), Arrays.asList("first", "second", "O'Brien"),
                l("existing rows keep their data after columns are added"));
        t.equal(items.getColumnAsList(String.class, "status"), Arrays.asList("new", "new", "new"),
                l("a column added with defaultValue fills the existing rows with the default"));
        t.equal(items.get(0).age, null, l("a column added without default is NULL in existing rows"));
        EvoV2 next = new EvoV2();
        next.setDatabase(db);
        next.name = "third";
        next.age = 3;
        next.notes = "long text";
        step("insert with the evolved model", next::tryInsert);
        t.equal(db.query(EvoV2.class).tryCount(), 4L, l("evolved table has 4 rows"));
    }

    // ------------------------------------------------------------------ README hand-built table

    private void readmeHandBuiltTable() throws Exception {
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS products"));
        try {
            github.alexozk.database.migration.Table table = db.table("products");
            table.serialID();
            table.string("name", 80).notnull();
            table.decimal("price", 10, 2);
            table.booleano("active").defaultValue("true");
            table.datetime("created");
            boolean created = table.create();
            t.check(created && db.hasTable("products"), l("README hand-built table example creates the table | "
                    + table.getCreateQuery()));
        } catch (Exception error) {
            t.check(false, l("README hand-built table example creates the table | " + TypeRoundTripTest.rootCause(error)));
        }
        try {
            db.tryExecuteUpdate("INSERT INTO products (name, price) VALUES (?, ?)", "Pen", 12345678.91);
            t.equal(db.query().table("products").getAsJsonArray().get(0).getAsJsonObject().get("price").getAsDouble(),
                    12345678.91, l("decimal(\"price\", 10, 2) keeps 12345678.91"));
        } catch (Exception error) {
            t.check(false, l("decimal(\"price\", 10, 2) keeps 12345678.91 | " + TypeRoundTripTest.rootCause(error)));
        }
    }

    // ------------------------------------------------------------------ export / restore

    private void exportRoundTrip() throws Exception {
        String binary = postgres ? "BYTEA" : "BLOB";
        // MySQL TIMESTAMP only holds 1970-2038 without milliseconds: DATETIME(3) holds the sample dates
        String stamp = mysql ? "DATETIME(3)" : "TIMESTAMP";
        for (String table : new String[]{"exp_src", "exp_dst"}) {
            db.tryExecuteVoid("DROP TABLE IF EXISTS " + table);
            db.tryExecuteVoid("CREATE TABLE " + table + " (id INTEGER PRIMARY KEY, txt VARCHAR(200), num DOUBLE PRECISION,"
                    + " flag BOOLEAN, ts " + stamp + ", bin " + binary + ")");
        }
        Object[][] data = {
            {1, "plain", 1.5, true, Timestamp.valueOf("2024-02-29 13:45:10.123"), new byte[]{1, 2, 3}},
            {2, "O'Brien ''double''", -0.25, false, Timestamp.valueOf("1969-12-31 23:59:59.999"), new byte[]{0, -1}},
            {3, "back\\slash\\", 1e-7, null, null, null},
            {4, "line\nbreak\ttab", 123456789.125, true, Timestamp.valueOf("2038-01-19 03:14:08"), new byte[0]},
            {5, "'; DROP TABLE exp_src; --", 0.0, false, Timestamp.valueOf("2000-01-01 00:00:00"), new byte[]{39}},
            {6, "日本 🎉 ç", null, true, Timestamp.valueOf("2024-06-30 23:59:59.5"), new byte[]{92, 39, 34}},
            {7, "", 42.0, false, Timestamp.valueOf("2024-01-01 12:00:00"), new byte[]{65}},
            {8, null, null, null, null, null}
        };
        for (Object[] row : data) {
            db.tryExecuteUpdate("INSERT INTO exp_src (id, txt, num, flag, ts, bin) VALUES (?, ?, ?, ?, ?, ?)", row);
        }
        String sql = db.query().table("exp_src").orderByAsc("id").getAsInsertSql();
        t.check(sql != null, l("getAsInsertSql exports the table"));
        if (sql == null) {
            return;
        }
        String restore = sql.replace("\"exp_src\"", "\"exp_dst\"").replace("`exp_src`", "`exp_dst`");
        try {
            db.tryExecuteVoid(restore);
            t.check(true, l("exported INSERT runs on the same database"));
        } catch (Exception error) {
            t.check(false, l("exported INSERT runs on the same database | " + TypeRoundTripTest.rootCause(error)));
            System.out.println(restore);
            return;
        }
        String[] columns = {"txt", "num", "flag", "ts", "bin"};
        for (String column : columns) {
            boolean same = true;
            String detail = "";
            for (Object[] row : data) {
                if ("bin".equals(column)) {
                    byte[] original = bytes("exp_src", (Integer) row[0]);
                    byte[] restored = bytes("exp_dst", (Integer) row[0]);
                    if (!Arrays.equals(original, restored)) {
                        same = false;
                        detail = "id=" + row[0] + " original=" + Arrays.toString(original) + " restored="
                                + Arrays.toString(restored) + " | exported as " + exportedValue(sql, (Integer) row[0]);
                        break;
                    }
                    continue;
                }
                JsonElement original = cell("exp_src", column, (Integer) row[0]);
                JsonElement restored = cell("exp_dst", column, (Integer) row[0]);
                if (!equivalent(original, restored)) {
                    same = false;
                    detail = "id=" + row[0] + " original=" + original + " restored=" + restored;
                    break;
                }
            }
            t.check(same, l("backup/restore keeps column " + column + (same ? "" : " | " + detail)));
        }
        String tableBackup = db.table("exp_src").getInsertSql();
        String identity = "\\[B@[0-9a-f]+";
        t.equal(tableBackup == null ? null : tableBackup.replaceAll(identity, "[B@"), sql.replaceAll(identity, "[B@"),
                l("migration.Table.getInsertSql matches Query.getAsInsertSql"));
    }

    private byte[] bytes(String table, int id) throws Exception {
        byte[][] holder = new byte[1][];
        db.tryExecute(rs -> {
            if (rs.next()) {
                holder[0] = rs.getBytes(1);
            }
        }, "SELECT bin FROM " + table + " WHERE id = ?", id);
        return holder[0];
    }

    private static String exportedValue(String sql, int id) {
        for (String line : sql.split("\n")) {
            if (line.startsWith("(" + id + " ,")) {
                return line.substring(line.lastIndexOf(" ,") + 2).replace(")", "").replace(";", "").replace(",", "");
            }
        }
        return "?";
    }

    private JsonElement cell(String table, String column, int id) throws Exception {
        JsonArray rows = db.tryExecuteAsJson("SELECT " + column + " FROM " + table + " WHERE id = " + id);
        JsonObject row = rows.get(0).getAsJsonObject();
        return row.get(column);
    }

    /** Values read through JDBC; byte arrays are compared through their hex text. */
    private boolean equivalent(JsonElement a, JsonElement b) {
        if (a == null || a.isJsonNull() || b == null || b.isJsonNull()) {
            return (a == null || a.isJsonNull()) && (b == null || b.isJsonNull());
        }
        if (a.isJsonPrimitive() && a.getAsJsonPrimitive().isNumber() && b.getAsJsonPrimitive().isNumber()) {
            return a.getAsDouble() == b.getAsDouble();
        }
        return a.equals(b);
    }
}
