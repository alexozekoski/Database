package github.alexozk.database;

import com.google.gson.JsonArray;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Migrations that change the type of existing columns or drop them, on a real database: no false positives for any supported
 * field type, the upgrade of old {@code NUMERIC} double columns, widening and converting columns that hold data,
 * atomic failure, rename plus type change, and (SQLite) a table rebuild that keeps keys, constraints, indexes,
 * triggers, extra columns and the AUTOINCREMENT sequence; dropping several columns at once, including indexed, unique,
 * keyword and camelCase columns.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class MigrationTypeChangeTest {

    // ---------------------------------------------------------------- models: version 1 and version 2 of one table

    @Table("mt_items")
    public static class ItemV1 extends ModelSerial<ItemV1> {

        @Column(value = "code", varchar = 20) public String code;
        @Column("qty") public Integer qty;
        @Column("amount") public String amount;
        @Column("label") public Integer label;
        @Column("price") public Double price;
        @Column(value = "note", varchar = 80) public String note;
    }

    @Table("mt_items")
    public static class ItemV2 extends ModelSerial<ItemV2> {

        @Column(value = "code", varchar = 80) public String code;
        @Column("qty") public Long qty;
        @Column("amount") public Integer amount;
        @Column("label") public String label;
        @Column(value = "price", numeric = 10, decimal = 2) public Double price;
        @Column(value = "note", varchar = 80) public String note;
    }

    /** Narrows {@code note} to 10 characters: fails on PostgreSQL when a longer value is stored. */
    @Table("mt_items")
    public static class ItemV3 extends ModelSerial<ItemV3> {

        @Column(value = "code", varchar = 80) public String code;
        @Column("qty") public Long qty;
        @Column("amount") public Integer amount;
        @Column("label") public String label;
        @Column(value = "price", numeric = 10, decimal = 2) public Double price;
        @Column(value = "note", varchar = 10) public String note;
        @Column(value = "code_num") public Integer codeAsNumber;
    }

    /** Model of a table created by an older version of the library, where Double was NUMERIC. */
    @Table("mt_legacy")
    public static class Legacy extends ModelSerial<Legacy> {

        @Column("ratio") public Double ratio;
        @Column("weight") public Float weight;
    }

    @Table("mt_rename")
    public static class RenameV1 extends ModelSerial<RenameV1> {

        @Column("old_total") public String total;
    }

    @Table("mt_rename")
    public static class RenameV2 extends ModelSerial<RenameV2> {

        @Column(value = "total", oldValue = "old_total") public Long total;
    }

    @Table("mt_parents")
    public static class Parent extends ModelSerial<Parent> {

        @Column(value = "name", notnull = true, unique = true) public String name;
    }

    @Table("mt_rich")
    public static class RichV1 extends ModelSerial<RichV1> {

        @Column(value = "email", notnull = true, unique = true) public String email;
        @Column(value = "status", defaultValue = "'new'") public String status;
        @Column(value = "score", index = true) public String score;
        @Column(value = "parent_id", foreignKey = Parent.class, onDelete = "CASCADE") public Long parent;
    }

    @Table("mt_rich")
    public static class RichV2 extends ModelSerial<RichV2> {

        @Column(value = "email", notnull = true, unique = true) public String email;
        @Column(value = "status", defaultValue = "'new'") public String status;
        @Column(value = "score", index = true) public Integer score;
        @Column(value = "parent_id", foreignKey = Parent.class, onDelete = "CASCADE") public Long parent;
    }

    @Table("mt_drop")
    public static class DropV1 extends ModelSerial<DropV1> {

        @Column(value = "name", notnull = true, unique = true) public String name;
        @Column(value = "legacy_code", unique = true, index = true) public String legacyCode;
        @Column(value = "tag", index = true) public String tag;
        @Column("notes") public String notes;
        @Column("group") public Integer group;
        @Column("oldName") public String oldName;
        @Column(value = "age", index = true) public Integer age;
    }

    @Table("mt_drop")
    public static class DropV2 extends ModelSerial<DropV2> {

        @Column(value = "name", notnull = true, unique = true) public String name;
        @Column(value = "age", index = true) public Integer age;
    }

    private static final String[] TABLES = {"mt_drop", "mt_rich", "mt_parents", "mt_items", "mt_legacy",
        "mt_rename", "mt_checked", "mt_audit"};

    private final TestKit t;
    private final Database db;
    private final boolean postgres;
    private final boolean mysql;
    /** PostgreSQL or MySQL: types are altered in place and compared exactly (no SQLite affinity, no rebuild). */
    private final boolean server;
    private final String target;

    private MigrationTypeChangeTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
        this.postgres = "postgres".equals(target);
        this.mysql = "mysql".equals(target);
        this.server = postgres || mysql;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("MigrationTypeChangeTest " + target);
        Database db = TestKit.open(args);
        MigrationTypeChangeTest test = new MigrationTypeChangeTest(t, db, target);
        try {
            test.cleanup();
            test.noFalsePositives();
            test.legacyNumericUpgrade();
            test.changesWithData();
            test.atomicFailure();
            test.renameAndChange();
            test.preservesStructure();
            test.inspectionAndOptOut();
            test.dropsColumns();
            if (!test.server) {
                test.refusesUnsupportedTables();
            }
        } finally {
            test.cleanup();
            db.tryDisconnect();
        }
        t.done();
    }

    private String l(String text) {
        return target + " " + text;
    }

    private void cleanup() {
        for (String table : TABLES) {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS " + table + (server ? " CASCADE" : "")));
        }
    }

    private String declared(String table, String column) throws Exception {
        for (github.alexozk.database.migration.Column col : db.getColumns(table)) {
            if (col.getName().equals(column)) {
                return col.getNativeType();
            }
        }
        return null;
    }

    private String canonical(String table, String column) throws Exception {
        String type = declared(table, column);
        return server ? github.alexozk.database.dialect.Dialect.canonicalType(type)
                : github.alexozk.database.dialect.Dialect.sqliteAffinity(type);
    }

    /** The index names of a table, as {@code [{"name": ...}]}. */
    private JsonArray indexes(String table) throws Exception {
        if (postgres) {
            return db.tryExecuteAsJson("SELECT indexname AS name FROM pg_indexes WHERE tablename = '" + table + "'");
        }
        if (mysql) {
            return db.tryExecuteAsJson("SELECT DISTINCT index_name AS name FROM information_schema.statistics"
                    + " WHERE table_schema = DATABASE() AND table_name = '" + table + "'");
        }
        return db.tryExecuteAsJson("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = '" + table + "'");
    }

    private static List<String> names(github.alexozk.database.migration.Column[] columns) {
        List<String> names = new ArrayList<>();
        for (github.alexozk.database.migration.Column column : columns) {
            names.add(column.getName());
        }
        return names;
    }

    // ---------------------------------------------------------------- no false positives

    private void noFalsePositives() throws Exception {
        Class<?>[][] groups = {{TypeRoundTripTest.Types.class}, {ModelJsonCastTest.Sample.class},
            {ModelBehaviourTest.Team.class, ModelBehaviourTest.User.class}, {SchemaAndExportTest.Reserved.class},
            {ItemV1.class}, {Parent.class, RichV1.class}, {Legacy.class}};
        for (Class<?>[] group : groups) {
            @SuppressWarnings("unchecked")
            Class<? extends github.alexozk.database.model.Model>[] types = (Class<? extends github.alexozk.database.model.Model>[]) group;
            for (Class<? extends github.alexozk.database.model.Model> type : types) {
                String label = type.getSimpleName();
                try {
                    TestKit.quietly(() -> Migration.drop(db, types));
                    Migration.migrate(db, types);
                    github.alexozk.database.migration.Table table = db.migrate(type);
                    t.check(table.getChangedColumns().length == 0 && table.getChangeTypeQuery() == null,
                            l("a freshly migrated " + label + " reports no type change | "
                                    + names(table.getChangedColumns()) + " " + table.getChangeTypeQuery()));
                    Migration.migrate(db, types);
                    t.check(true, l("migrating " + label + " again works"));
                } catch (Exception error) {
                    t.check(false, l("migrate " + label + " twice | " + TypeRoundTripTest.rootCause(error)));
                }
            }
            TestKit.quietly(() -> {
                for (int i = types.length - 1; i >= 0; i--) {
                    Migration.drop(db, types[i]);
                }
            });
        }
    }

    // ---------------------------------------------------------------- old NUMERIC double columns

    private void legacyNumericUpgrade() throws Exception {
        String id = postgres ? "id BIGSERIAL PRIMARY KEY" : mysql ? "id BIGINT AUTO_INCREMENT PRIMARY KEY"
                : "id INTEGER PRIMARY KEY AUTOINCREMENT";
        db.tryExecuteVoid("CREATE TABLE mt_legacy (" + id + ", created TIMESTAMP NOT NULL, updated TIMESTAMP NOT NULL,"
                + " ratio NUMERIC, weight NUMERIC)");
        db.tryExecuteUpdate("INSERT INTO mt_legacy (created, updated, ratio, weight) VALUES (?, ?, ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0), new java.math.BigDecimal("2.5"),
                new java.math.BigDecimal("0.125"));
        List<String> pending = names(db.migrate(Legacy.class).getChangedColumns());
        t.equal(pending, Arrays.asList("ratio", "weight"), l("NUMERIC columns of Double/Float fields are reported"));
        try {
            Migration.migrate(db, Legacy.class);
            t.check(true, l("migrate converts NUMERIC columns of Double/Float fields"));
        } catch (Exception error) {
            t.check(false, l("migrate converts NUMERIC columns | " + TypeRoundTripTest.rootCause(error)));
            return;
        }
        t.equal(canonical("mt_legacy", "ratio"), server ? "DOUBLE" : "REAL", l("ratio is DOUBLE PRECISION now"));
        Legacy old = db.query(Legacy.class).orderByAsc("id").tryFirst();
        t.equal(old.ratio, 2.5, l("existing ratio value is kept"));
        t.equal(old.weight, 0.125f, l("existing weight value is kept"));
        Legacy fresh = new Legacy();
        fresh.setDatabase(db);
        fresh.ratio = Math.PI;
        fresh.weight = 123456.79f;
        fresh.tryInsert();
        Legacy read = db.query(Legacy.class).where("id", fresh.id).tryFirst();
        t.equal(read.ratio, Math.PI, l("after the upgrade a Double keeps all its digits"));
        t.equal(read.weight, 123456.79f, l("after the upgrade a Float keeps all its digits"));
        t.equal(db.migrate(Legacy.class).getChangedColumns().length, 0, l("nothing is pending after the upgrade"));
    }

    // ---------------------------------------------------------------- conversions with data

    private void changesWithData() throws Exception {
        Migration.migrate(db, ItemV1.class);
        ItemV1 item = new ItemV1();
        item.setDatabase(db);
        item.code = "A-1";
        item.qty = 7;
        item.amount = "42";
        item.label = 15;
        item.price = 3.14159;
        item.note = "kept";
        item.tryInsert();
        github.alexozk.database.migration.Table pending = db.migrate(ItemV2.class);
        List<String> expected = server ? Arrays.asList("code", "qty", "amount", "label", "price")
                : Arrays.asList("amount", "label", "price");
        t.equal(names(pending.getChangedColumns()), expected, l("changed columns are detected"
                + (server ? "" : " (SQLite compares type affinity: VARCHAR length and INTEGER/BIGINT do not matter)")));
        try {
            Migration.migrate(db, ItemV2.class);
            t.check(true, l("migrate applies the type changes"));
        } catch (Exception error) {
            t.check(false, l("migrate applies the type changes | " + TypeRoundTripTest.rootCause(error)));
            return;
        }
        ItemV2 read = db.query(ItemV2.class).where("id", item.id).tryFirst();
        t.equal(read.code, "A-1", l("VARCHAR(20) -> VARCHAR(80) keeps the text"));
        t.equal(read.qty, 7L, l("INTEGER -> BIGINT keeps the number"));
        t.equal(read.amount, 42, l("text '42' -> INTEGER becomes 42"));
        t.equal(read.label, "15", l("INTEGER 15 -> VARCHAR becomes '15'"));
        t.equal(read.price, server ? 3.14 : 3.14159, l("DOUBLE -> DECIMAL(10,2)"
                + (server ? " rounds to the scale" : " (SQLite does not enforce the scale)")));
        t.equal(read.note, "kept", l("unchanged column keeps its value"));
        ItemV2 big = new ItemV2();
        big.setDatabase(db);
        big.code = "X".repeat(80);
        big.qty = Long.MAX_VALUE;
        big.amount = 1;
        big.label = "text";
        big.price = 12345678.91;
        t.succeeds(big::tryInsert, l("values that only fit the new types can be inserted"));
        ItemV2 bigRead = db.query(ItemV2.class).where("id", big.id).tryFirst();
        t.equal(bigRead == null ? null : bigRead.qty, Long.MAX_VALUE, l("BIGINT column keeps Long.MAX_VALUE"));
        t.equal(db.migrate(ItemV2.class).getChangedColumns().length, 0, l("nothing is pending after the change"));
    }

    // ---------------------------------------------------------------- failure leaves the table untouched

    private void atomicFailure() throws Exception {
        db.tryExecuteUpdate("UPDATE mt_items SET note = ? WHERE code = ?", "this note is longer than ten", "A-1");
        String noteBefore = declared("mt_items", "note");
        long rows = db.query().table("mt_items").tryCount();
        if (server) {
            t.rejects(Exception.class, () -> Migration.migrate(db, ItemV3.class),
                    l("narrowing VARCHAR(80) -> VARCHAR(10) with a longer value fails"));
            t.equal(declared("mt_items", "note"), noteBefore, l("the failed change left the type as it was"));
            t.check(!db.hasTable("mt_items__migration"), l("no temporary table is left behind"));
            List<String> columns = new ArrayList<>();
            for (github.alexozk.database.migration.Column column : db.getColumns("mt_items")) {
                columns.add(column.getName());
            }
            t.check(!columns.contains("code_num"), l("a failed type change stops the migration before new columns are"
                    + " added | " + columns));
        } else {
            t.succeeds(() -> Migration.migrate(db, ItemV3.class),
                    l("SQLite does not enforce VARCHAR length, so narrowing is not a type change"));
        }
        t.equal(db.query().table("mt_items").tryCount(), rows, l("rows are intact after the narrowing attempt"));
        t.equal(db.query(ItemV2.class).where("code", "A-1").tryFirst().note, "this note is longer than ten",
                l("the long value is intact"));
    }

    // ---------------------------------------------------------------- rename + type change

    private void renameAndChange() throws Exception {
        Migration.migrate(db, RenameV1.class);
        RenameV1 row = new RenameV1();
        row.setDatabase(db);
        row.total = "1234567890123";
        row.tryInsert();
        try {
            Migration.migrate(db, RenameV2.class);
            RenameV2 read = db.query(RenameV2.class).where("id", row.id).tryFirst();
            t.equal(read.total, 1234567890123L, l("a column renamed by oldValue and changed to BIGINT keeps its value"));
            t.equal(canonical("mt_rename", "total"), server ? "BIGINT" : "INTEGER", l("renamed column has the new type"));
        } catch (Exception error) {
            t.check(false, l("rename + type change | " + TypeRoundTripTest.rootCause(error)));
        }
    }

    // ---------------------------------------------------------------- structure is preserved

    private void preservesStructure() throws Exception {
        Migration.migrate(db, Parent.class, RichV1.class);
        Parent parent = new Parent();
        parent.setDatabase(db);
        parent.name = "root";
        parent.tryInsert();
        for (int i = 1; i <= 5; i++) {
            RichV1 rich = new RichV1();
            rich.setDatabase(db);
            rich.email = "user" + i + "@example.com";
            rich.score = String.valueOf(i * 10);
            rich.parent = parent.id;
            rich.tryInsert();
        }
        db.tryExecuteUpdate("DELETE FROM mt_rich WHERE email = ?", "user5@example.com");
        db.tryExecuteVoid("ALTER TABLE mt_rich ADD COLUMN extra VARCHAR(30)");
        db.tryExecuteUpdate("UPDATE mt_rich SET extra = ? WHERE email = ?", "outside the model", "user1@example.com");
        db.tryExecuteVoid("CREATE INDEX mt_rich_extra_idx ON mt_rich (extra)");
        db.tryExecuteVoid("CREATE TABLE mt_audit (email VARCHAR(80))");
        if (postgres) {
            db.tryExecuteVoid("CREATE OR REPLACE FUNCTION mt_audit_fn() RETURNS trigger AS $$ BEGIN"
                    + " INSERT INTO mt_audit (email) VALUES (NEW.email); RETURN NEW; END $$ LANGUAGE plpgsql");
            db.tryExecuteVoid("CREATE TRIGGER mt_rich_audit AFTER INSERT ON mt_rich FOR EACH ROW EXECUTE FUNCTION mt_audit_fn()");
        } else if (mysql) {
            db.tryExecuteVoid("CREATE TRIGGER mt_rich_audit AFTER INSERT ON mt_rich FOR EACH ROW"
                    + " INSERT INTO mt_audit (email) VALUES (NEW.email)");
        } else {
            db.tryExecuteVoid("CREATE TRIGGER mt_rich_audit AFTER INSERT ON mt_rich BEGIN"
                    + " INSERT INTO mt_audit (email) VALUES (NEW.email); END");
        }

        try {
            Migration.migrate(db, true, false, Parent.class, RichV2.class); // keep the column outside the model
            t.check(true, l("type change on a table with constraints, indexes, trigger and extra column"));
        } catch (Exception error) {
            t.check(false, l("type change on a rich table | " + TypeRoundTripTest.rootCause(error)));
            return;
        }
        t.equal(canonical("mt_rich", "score"), "INTEGER", l("score is INTEGER now"));
        t.equal(db.query(RichV2.class).orderByAsc("id").tryGet().getColumnAsList(Integer.class, "score"),
                Arrays.asList(10, 20, 30, 40), l("score values are converted and kept"));
        t.equal(db.tryExecuteAsJson("SELECT extra FROM mt_rich WHERE email = 'user1@example.com'").get(0)
                .getAsJsonObject().get("extra").getAsString(), "outside the model", l("extra column outside the model is kept"));
        t.rejects(Exception.class, () -> db.tryExecuteUpdate("INSERT INTO mt_rich (email, created, updated) VALUES (?, ?, ?)",
                "user1@example.com", new java.sql.Timestamp(0), new java.sql.Timestamp(0)), l("UNIQUE(email) is still enforced"));
        t.rejects(Exception.class, () -> db.tryExecuteUpdate("INSERT INTO mt_rich (email, created, updated) VALUES (?, ?, ?)",
                null, new java.sql.Timestamp(0), new java.sql.Timestamp(0)), l("NOT NULL(email) is still enforced"));
        RichV2 next = new RichV2();
        next.setDatabase(db);
        next.email = "user6@example.com";
        next.score = 60;
        next.parent = parent.id;
        next.tryInsert();
        next.tryRefresh();
        t.equal(next.status, "new", l("DEFAULT of status still applies"));
        t.check(next.id > 5, l("AUTOINCREMENT does not reuse the id of a deleted row | id=" + next.id));
        t.equal(db.tryExecuteAsJson("SELECT COUNT(*) AS total FROM mt_audit").get(0).getAsJsonObject().get("total")
                .getAsLong(), 1L, l("trigger still fires after the change"));
        JsonArray indexes = indexes("mt_rich");
        List<String> indexNames = new ArrayList<>();
        for (int i = 0; i < indexes.size(); i++) {
            indexNames.add(indexes.get(i).getAsJsonObject().get("name").getAsString());
        }
        t.check(indexNames.contains("mt_rich_extra_idx") && indexNames.contains("index_mt_rich_score"),
                l("custom and model indexes are kept | " + indexNames));
        if (!server) {
            JsonArray keys = db.tryExecuteAsJson("PRAGMA foreign_key_list(mt_rich)");
            t.check(keys.size() == 1 && "mt_parents".equals(keys.get(0).getAsJsonObject().get("table").getAsString())
                    && "CASCADE".equals(keys.get(0).getAsJsonObject().get("on_delete").getAsString()),
                    l("foreign key with ON DELETE CASCADE is kept | " + keys));
            t.equal(db.tryExecuteAsJson("PRAGMA legacy_alter_table").get(0).getAsJsonObject()
                    .get("legacy_alter_table").getAsInt(), 0, l("legacy_alter_table is restored"));
        }
        t.equal(db.migrate(RichV2.class).getChangedColumns().length, 0, l("nothing is pending after the rebuild"));
        if (postgres) {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TRIGGER IF EXISTS mt_rich_audit ON mt_rich"));
            TestKit.quietly(() -> db.tryExecuteVoid("DROP FUNCTION IF EXISTS mt_audit_fn()"));
        }
    }

    // ---------------------------------------------------------------- inspection and opt-out

    private void inspectionAndOptOut() throws Exception {
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS mt_items"));
        Migration.migrate(db, ItemV1.class);
        github.alexozk.database.migration.Table table = db.migrate(ItemV2.class);
        String sql = table.getChangeTypeQuery();
        t.check(sql != null && sql.contains(postgres ? "ALTER COLUMN" : mysql ? "MODIFY COLUMN" : "CREATE TABLE"),
                l("getChangeTypeQuery shows the pending SQL before applying it"));
        Migration.migrate(db, false, false, ItemV2.class);
        t.check(db.migrate(ItemV2.class).getChangedColumns().length > 0,
                l("Migration.migrate(db, false, false, ...) does not change types"));
    }

    // ---------------------------------------------------------------- dropping columns

    private void dropsColumns() throws Exception {
        Migration.migrate(db, DropV1.class);
        for (int i = 1; i <= 4; i++) {
            DropV1 row = new DropV1();
            row.setDatabase(db);
            row.name = "row" + i;
            row.legacyCode = "L" + i;
            row.tag = "t" + i;
            row.notes = "n" + i;
            row.group = i;
            row.oldName = "o" + i;
            row.age = 20 + i;
            row.tryInsert();
        }
        db.tryExecuteUpdate("DELETE FROM mt_drop WHERE name = ?", "row4");
        github.alexozk.database.migration.Table pending = db.migrate(DropV2.class);
        t.equal(names(pending.getDeletedColumns()), Arrays.asList("legacy_code", "tag", "notes", "group", "oldName"),
                l("the five removed columns are reported"));
        String sql = pending.getDropColumnsQuery();
        t.check(sql != null && (postgres ? sql.contains("DROP COLUMN \"group\"") : mysql ? sql.contains("DROP COLUMN `group`")
                : sql.contains("CREATE TABLE")), l("getDropColumnsQuery shows what will run (" + (server ? "quoted names" : "SQLite rebuild") + ")"));
        try {
            Migration.migrate(db, DropV2.class);
            t.check(true, l("dropping indexed, unique, keyword and camelCase columns at once works"));
        } catch (Exception error) {
            t.check(false, l("dropping indexed, unique, keyword and camelCase columns | " + TypeRoundTripTest.rootCause(error)));
            return;
        }
        List<String> left = new ArrayList<>();
        for (github.alexozk.database.migration.Column column : db.getColumns("mt_drop")) {
            left.add(column.getName());
        }
        t.check(!left.contains("legacy_code") && !left.contains("tag") && !left.contains("notes")
                && !left.contains("group") && !left.contains("oldName"), l("every removed column is gone | " + left));
        t.equal(db.query(DropV2.class).orderByAsc("id").tryGet().getColumnAsList(Integer.class, "age"),
                Arrays.asList(21, 22, 23), l("remaining columns keep their data"));
        t.rejects(Exception.class, () -> db.tryExecuteUpdate("INSERT INTO mt_drop (name, created, updated) VALUES (?, ?, ?)",
                "row1", new java.sql.Timestamp(0), new java.sql.Timestamp(0)), l("UNIQUE(name) is still enforced"));
        DropV2 next = new DropV2();
        next.setDatabase(db);
        next.name = "row5";
        next.age = 25;
        next.tryInsert();
        t.check(next.id > 4, l("the id of the deleted row is not reused after the drop | id=" + next.id));
        JsonArray indexes = indexes("mt_drop");
        List<String> indexNames = new ArrayList<>();
        for (int i = 0; i < indexes.size(); i++) {
            indexNames.add(indexes.get(i).getAsJsonObject().get("name").getAsString());
        }
        t.check(indexNames.contains("index_mt_drop_age") && !indexNames.contains("index_mt_drop_tag")
                && !indexNames.contains("index_mt_drop_legacy_code"), l("index of a kept column stays, indexes of dropped"
                + " columns are gone | " + indexNames));
        github.alexozk.database.migration.Table after = db.migrate(DropV2.class);
        t.check(after.getDeletedColumns().length == 0 && after.getDropColumnsQuery() == null,
                l("nothing is pending after the drop"));
    }

    // ---------------------------------------------------------------- SQLite tables the rebuild cannot reproduce

    private void refusesUnsupportedTables() throws Exception {
        db.tryExecuteVoid("DROP TABLE IF EXISTS mt_legacy");
        db.tryExecuteVoid("CREATE TABLE mt_legacy (id INTEGER PRIMARY KEY AUTOINCREMENT, created TIMESTAMP NOT NULL,"
                + " updated TIMESTAMP NOT NULL, ratio NUMERIC CHECK (ratio >= 0), weight NUMERIC)");
        db.tryExecuteUpdate("INSERT INTO mt_legacy (created, updated, ratio, weight) VALUES (0, 0, 1, 2)");
        try {
            Migration.migrate(db, Legacy.class);
            t.check(false, l("a table with CHECK constraints is not rebuilt silently"));
        } catch (Exception error) {
            t.check(String.valueOf(error.getMessage()).contains("by hand"),
                    l("a table with CHECK constraints is refused with a clear message | " + error.getMessage()));
        }
        t.equal(db.query().table("mt_legacy").tryCount(), 1L, l("the refused table is intact"));
        t.check(db.tryExecuteAsJson("SELECT sql FROM sqlite_master WHERE name = 'mt_legacy'").get(0).getAsJsonObject()
                .get("sql").getAsString().contains("CHECK"), l("the CHECK constraint is still there"));
    }
}
