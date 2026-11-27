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
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The flags of existing columns and the order of tables in migrations, on real databases:
 * <ul>
 * <li>{@code NOT NULL}, {@code UNIQUE} and {@code DEFAULT} added, changed and removed in the model are applied to the
 * existing column, in one transaction, keeping the rows, the other indexes and the other flags; a change that the
 * rows break (a {@code NULL}, a repeated value) fails and leaves the table as it was;</li>
 * <li>migrating the same model again changes nothing, whatever way the database writes the defaults back;</li>
 * <li>{@link Migration#sortByDependencies(List)} puts referenced models first, keeps the order otherwise and copes
 * with self references and cycles;</li>
 * <li>{@link SeederUtil} seeds in one transaction: a bad row leaves nothing behind;</li>
 * <li>{@link Migration#drop(Database, List)} drops tables that reference each other (SQLite).</li>
 * </ul>
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class MigrationFlagsTest {

    // ------------------------------------------------------------------ flags of existing columns

    /** The starting point: code indexed and nullable, label with a default, note unique since the table was created. */
    @Table("mf_items")
    public static class ItemA extends ModelSerial<ItemA> {

        @Column(value = "code", index = true) public String code;
        @Column("qty") public Integer qty;
        @Column(value = "label", defaultValue = "'none'") public String label;
        @Column(value = "note", unique = true) public String note;
        @Column("active") public Boolean active;
        @Column("price") public Double price;
    }

    /** Every flag changes: NOT NULL added, defaults added and removed, UNIQUE removed. */
    @Table("mf_items")
    public static class ItemB extends ModelSerial<ItemB> {

        @Column(value = "code", index = true, notnull = true) public String code;
        @Column(value = "qty", defaultValue = "0") public Integer qty;
        @Column("label") public String label;
        @Column("note") public String note;
        @Column(value = "active", defaultValue = "true") public Boolean active;
        @Column(value = "price", defaultValue = "-1.5") public Double price;
    }

    /** Back to the flags of ItemA, with label getting another default. */
    @Table("mf_items")
    public static class ItemC extends ModelSerial<ItemC> {

        @Column(value = "code", index = true) public String code;
        @Column("qty") public Integer qty;
        @Column(value = "label", defaultValue = "'other'") public String label;
        @Column(value = "note", unique = true) public String note;
        @Column("active") public Boolean active;
        @Column("price") public Double price;
    }

    /** Defaults in the forms the databases rewrite: casts, quotes, keywords, signs and decimals. */
    @Table("mf_defaults")
    public static class Defaults extends ModelSerial<Defaults> {

        @Column(value = "text_value", defaultValue = "'abc'") public String text;
        @Column(value = "quoted", defaultValue = "'it''s'") public String quoted;
        @Column(value = "empty_text", defaultValue = "''") public String emptyText;
        @Column(value = "spaced", defaultValue = "'a b'") public String spaced;
        @Column(value = "whole", defaultValue = "42") public Integer whole;
        @Column(value = "negative", defaultValue = "-7") public Integer negative;
        @Column(value = "fraction", defaultValue = "2.5") public Double fraction;
        @Column(value = "flag", defaultValue = "false") public Boolean flag;
        @Column(value = "stamp", defaultValue = "CURRENT_TIMESTAMP") public Timestamp stamp;
        @Column(value = "required", notnull = true, defaultValue = "'x'") public String required;
        @Column(value = "unique_text", unique = true) public String uniqueText;
    }

    @Table("mf_amounts")
    public static class AmountV1 extends ModelSerial<AmountV1> {

        @Column("amount") public Integer amount;
    }

    /** amount becomes text, NOT NULL and with a default in the same migration. */
    @Table("mf_amounts")
    public static class AmountV2 extends ModelSerial<AmountV2> {

        @Column(value = "amount", notnull = true, defaultValue = "'0'") public String amount;
    }

    // ------------------------------------------------------------------ indexes removed from the model

    @Table("mf_idx")
    public static class IndexV1 extends ModelSerial<IndexV1> {

        @Column(value = "code", index = true) public String code;
        @Column(value = "qty", index = true) public Integer qty;
        @Column(value = "label", index = true, indexName = "label_custom") public String label;
        @Column(value = "title", index = true) public String title;
        @Column("extra") public String extra;
    }

    /** code loses its index, qty moves to a custom name, label (custom name) loses its index. */
    @Table("mf_idx")
    public static class IndexV2 extends ModelSerial<IndexV2> {

        @Column("code") public String code;
        @Column(value = "qty", index = true, indexName = "qty_custom") public Integer qty;
        @Column("label") public String label;
        @Column(value = "title", index = true) public String title;
        @Column("extra") public String extra;
    }

    /** title is renamed to heading and loses its index. */
    @Table("mf_idx")
    public static class IndexV3 extends ModelSerial<IndexV3> {

        @Column("code") public String code;
        @Column(value = "qty", index = true, indexName = "qty_custom") public Integer qty;
        @Column("label") public String label;
        @Column(value = "heading", oldValue = "title") public String heading;
        @Column("extra") public String extra;
    }

    // ------------------------------------------------------------------ order of tables

    @Table("mf_parents")
    public static class Parent extends ModelSerial<Parent> {

        @Column("name") public String name;
    }

    @Table("mf_children")
    public static class Child extends ModelSerial<Child> {

        @Column(value = "parent_id", foreignKey = Parent.class) public Long parentId;
    }

    @Table("mf_grandchildren")
    public static class GrandChild extends ModelSerial<GrandChild> {

        @Column(value = "child_id", foreignKey = Child.class) public Long childId;
    }

    @Table("mf_loose_one")
    public static class LooseOne extends ModelSerial<LooseOne> {

        @Column("name") public String name;
    }

    @Table("mf_loose_two")
    public static class LooseTwo extends ModelSerial<LooseTwo> {

        @Column("name") public String name;
    }

    @Table("mf_nodes")
    public static class Node extends ModelSerial<Node> {

        @Column(value = "parent_id", foreignKey = Node.class) public Long parentId;
    }

    @Table("mf_cycle_a")
    public static class CycleA extends ModelSerial<CycleA> {

        @Column(value = "b_id", foreignKey = CycleB.class) public Long bId;
    }

    @Table("mf_cycle_b")
    public static class CycleB extends ModelSerial<CycleB> {

        @Column(value = "a_id", foreignKey = CycleA.class) public Long aId;
    }

    private static final String[] TABLES = {"mf_grandchildren", "mf_children", "mf_parents", "mf_items", "mf_defaults",
        "mf_amounts", "mf_idx", "mf_nodes", "mf_cycle_a", "mf_cycle_b", "mf_items__migration"};

    private final TestKit t;
    private final Database db;
    private final String target;
    private final boolean sqlite;
    /** MySQL commits each DDL statement on its own, so a failed change can leave earlier statements applied. */
    private final boolean mysql;

    private MigrationFlagsTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
        this.sqlite = "sqlite".equals(target);
        this.mysql = "mysql".equals(target);
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("MigrationFlagsTest " + target);
        Database db = TestKit.open(args);
        MigrationFlagsTest test = new MigrationFlagsTest(t, db, target);
        try {
            test.cleanup();
            test.flagsChange();
            test.flagsRevert();
            test.failedFlagsRollBack();
            test.defaultsAreStable();
            test.typeAndFlagsTogether();
            test.indexRemoval();
            test.sortByDependencies();
            test.seedIsAtomic();
            test.dropCycle();
        } finally {
            test.cleanup();
            db.tryDisconnect();
        }
        t.done();
    }

    private void cleanup() {
        for (String table : TABLES) {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS " + table + (sqlite ? "" : " CASCADE")));
        }
    }

    private String l(String text) {
        return target + " " + text;
    }

    private github.alexozk.database.migration.Column column(String table, String name) throws Exception {
        for (github.alexozk.database.migration.Column column : db.getColumns(table)) {
            if (column.getName().equalsIgnoreCase(name)) {
                return column;
            }
        }
        return null;
    }

    private JsonArray rows(String sql) throws Exception {
        return db.tryExecuteAsJson(sql);
    }

    private boolean fails(TestKit.ThrowingRunnable action) {
        try {
            action.run();
            return false;
        } catch (Exception error) {
            return true;
        }
    }

    private int insert(String sql, Object... values) throws Exception {
        Object[] all = Arrays.copyOf(values, values.length + 2);
        all[values.length] = new Timestamp(0);
        all[values.length + 1] = new Timestamp(0);
        return db.tryExecuteUpdate(sql, all);
    }

    private String text(JsonObject row, String name) {
        return row.get(name) == null || row.get(name).isJsonNull() ? null : row.get(name).getAsString();
    }

    // ------------------------------------------------------------------ flags

    private void flagsChange() throws Exception {
        Migration.migrate(db, ItemA.class);
        insert("INSERT INTO mf_items (code, qty, note, price, created, updated) VALUES ('a', 1, 'n1', 9.5, ?, ?)");
        insert("INSERT INTO mf_items (code, qty, note, price, created, updated) VALUES ('b', 2, 'n2', 3.25, ?, ?)");
        t.check(column("mf_items", "note").isUnique(), l("a UNIQUE declared with the table is read back by getColumns"));
        t.check(!column("mf_items", "code").isUnique(), l("a plain index is not read as UNIQUE"));

        github.alexozk.database.migration.Table pending = db.migrate(ItemB.class);
        List<String> names = new ArrayList<>();
        for (github.alexozk.database.migration.Column column : pending.getChangedFlagColumns()) {
            names.add(column.getName());
        }
        t.equal(String.join(",", names), "code,qty,label,note,active,price",
                l("getChangedFlagColumns lists every column whose flags differ, and only those"));
        t.check(!pending.getChangeFlagsQueries().isEmpty(), l("getChangeFlagsQueries shows the statements before running them"));
        t.check(column("mf_items", "qty").getDefaultValue() == null, l("inspecting the pending migration changes nothing"));

        Migration.migrate(db, ItemB.class);
        t.check(column("mf_items", "code").isNotnull(), l("NOT NULL is added"));
        t.check(fails(() -> insert("INSERT INTO mf_items (code, created, updated) VALUES (NULL, ?, ?)")),
                l("the new NOT NULL is enforced"));
        insert("INSERT INTO mf_items (code, note, created, updated) VALUES ('c', 'n1', ?, ?)");
        t.check(!column("mf_items", "note").isUnique(), l("UNIQUE declared with the table is removed"));
        JsonObject c = rows("SELECT qty, label, active, price FROM mf_items WHERE code = 'c'").get(0).getAsJsonObject();
        t.equal(text(c, "qty"), "0", l("a DEFAULT added to an existing column is used"));
        t.equal(text(c, "label"), null, l("a DEFAULT removed from the model is dropped"));
        t.check(c.get("active") != null && !c.get("active").isJsonNull()
                && ("true".equals(text(c, "active")) || "1".equals(text(c, "active"))), l("a boolean DEFAULT is added") + " " + c);
        t.check(c.get("price") != null && !c.get("price").isJsonNull() && c.get("price").getAsDouble() == -1.5,
                l("a negative decimal DEFAULT is added") + " " + c);

        JsonArray kept = rows("SELECT code, qty, note, price FROM mf_items WHERE code IN ('a', 'b') ORDER BY code");
        t.check(kept.size() == 2 && "1".equals(text(kept.get(0).getAsJsonObject(), "qty"))
                && kept.get(1).getAsJsonObject().get("price").getAsDouble() == 3.25
                && "n2".equals(text(kept.get(1).getAsJsonObject(), "note")), l("the rows keep their values") + " " + kept);
        t.check(column("mf_items", "code").isIndex(), l("the other index of the table is kept"));
        t.check(rows("SELECT id FROM mf_items").size() == 3, l("no row is lost"));
        if (sqlite) {
            t.check(!db.hasTable("mf_items__migration"), l("the rebuild leaves no temporary table"));
            t.equal(rows("PRAGMA foreign_keys").get(0).getAsJsonObject().get("foreign_keys").getAsInt(), 1,
                    l("foreign keys are enforced again after the rebuild"));
        }
        ItemB added = new ItemB();
        added.setDatabase(db);
        added.code = "d";
        added.tryInsert();
        t.check(added.getId() != null && added.getId() > 3, l("ids keep growing after the change"));

        github.alexozk.database.migration.Table again = db.migrate(ItemB.class);
        t.equal(again.getChangedFlagColumns().length, 0, l("migrating the same model again finds no flag change"));
        t.check(again.getChangeFlagsQueries().isEmpty(), l("migrating the same model again has no flag statement"));
    }

    private void flagsRevert() throws Exception {
        TestKit.quietly(() -> db.tryExecuteUpdate("DELETE FROM mf_items WHERE code = 'c'"));
        Migration.migrate(db, ItemC.class);
        t.check(!column("mf_items", "code").isNotnull(), l("NOT NULL is removed"));
        insert("INSERT INTO mf_items (code, created, updated) VALUES (NULL, ?, ?)");
        t.check(column("mf_items", "note").isUnique(), l("UNIQUE is added to an existing column"));
        t.check(fails(() -> insert("INSERT INTO mf_items (code, note, created, updated) VALUES ('e', 'n1', ?, ?)")),
                l("the new UNIQUE is enforced"));
        insert("INSERT INTO mf_items (code, created, updated) VALUES ('f', ?, ?)");
        JsonObject f = rows("SELECT qty, label FROM mf_items WHERE code = 'f'").get(0).getAsJsonObject();
        t.equal(text(f, "label"), "other", l("a DEFAULT is set on a column that had none"));
        t.equal(text(f, "qty"), null, l("the DEFAULT of qty is dropped"));
        t.equal(db.migrate(ItemC.class).getChangedFlagColumns().length, 0, l("ItemC again finds no flag change"));

        TestKit.quietly(() -> db.tryExecuteUpdate("DELETE FROM mf_items WHERE code IS NULL"));
        List<String> statements = db.migrate(ItemB.class).getChangeFlagsQueries();
        if (sqlite) {
            t.check(statements.stream().anyMatch(s -> s.contains("CREATE TABLE")),
                    l("SQLite rebuilds the table to change NOT NULL and DEFAULT"));
        } else {
            t.check(statements.stream().noneMatch(s -> s.contains("CREATE TABLE")), l("PostgreSQL alters the columns in place"));
        }
    }

    private void failedFlagsRollBack() throws Exception {
        insert("INSERT INTO mf_items (code, note, created, updated) VALUES (NULL, 'n9', ?, ?)");
        int before = rows("SELECT id FROM mf_items").size();
        t.check(fails(() -> Migration.migrate(db, ItemB.class)), l("NOT NULL on a column with NULL values fails"));
        t.check(!column("mf_items", "code").isNotnull(), l("the failed change leaves the column nullable"));
        t.check(column("mf_items", "note").isUnique(), l("the other flags of the failed change are not applied either"));
        t.check(column("mf_items", "qty").getDefaultValue() == null, l("no DEFAULT of the failed change is applied"));
        t.equal(rows("SELECT id FROM mf_items").size(), before, l("the rows survive the failed change"));
        if (sqlite) {
            t.check(!db.hasTable("mf_items__migration"), l("the failed rebuild leaves no temporary table"));
        }
        TestKit.quietly(() -> db.tryExecuteUpdate("DELETE FROM mf_items WHERE code IS NULL"));

        Migration.migrate(db, ItemB.class);
        insert("INSERT INTO mf_items (code, note, created, updated) VALUES ('g', 'n2', ?, ?)");
        t.check(fails(() -> Migration.migrate(db, ItemC.class)), l("UNIQUE on a column with repeated values fails"));
        t.check(!column("mf_items", "note").isUnique(), l("the failed UNIQUE leaves the column as it was"));
        if (!mysql) {
            t.check(column("mf_items", "code").isNotnull(), l("the failed UNIQUE change keeps NOT NULL of code"));
        }
        t.equal(rows("SELECT id FROM mf_items WHERE note = 'n2'").size(), 2, l("the repeated rows survive the failed change"));
    }

    private void defaultsAreStable() throws Exception {
        Migration.migrate(db, Defaults.class);
        github.alexozk.database.migration.Table again = db.migrate(Defaults.class);
        List<String> changed = new ArrayList<>();
        for (github.alexozk.database.migration.Column column : again.getChangedFlagColumns()) {
            changed.add(column.getName() + "=" + column.getDefaultValue());
        }
        t.check(changed.isEmpty(), l("defaults read back from the database match the model (no false change)") + " " + changed);
        insert("INSERT INTO mf_defaults (created, updated) VALUES (?, ?)");
        JsonObject row = rows("SELECT text_value, quoted, empty_text, spaced, whole, negative, fraction, required "
                + "FROM mf_defaults").get(0).getAsJsonObject();
        t.check("abc".equals(text(row, "text_value")) && "it's".equals(text(row, "quoted")) && "".equals(text(row, "empty_text"))
                && "a b".equals(text(row, "spaced")) && "42".equals(text(row, "whole")) && "-7".equals(text(row, "negative"))
                && row.get("fraction").getAsDouble() == 2.5 && "x".equals(text(row, "required")),
                l("the defaults are applied as written") + " " + row);
        Migration.migrate(db, Defaults.class);
        t.equal(rows("SELECT id FROM mf_defaults").size(), 1, l("a second migration of the defaults keeps the row"));

        t.check(github.alexozk.database.migration.Column.sameDefault("'a'::character varying", "'a'"),
                l("sameDefault ignores PostgreSQL casts"));
        t.check(github.alexozk.database.migration.Column.sameDefault("('-1'::integer)", "-1"),
                l("sameDefault ignores parentheses and quotes around numbers"));
        t.check(github.alexozk.database.migration.Column.sameDefault("now()", "CURRENT_TIMESTAMP"),
                l("sameDefault treats now() as CURRENT_TIMESTAMP"));
        t.check(github.alexozk.database.migration.Column.sameDefault("inactive", "'inactive'"),
                l("sameDefault accepts the unquoted strings MySQL returns"));
        t.check(github.alexozk.database.migration.Column.sameDefault("a b", "'a b'"),
                l("sameDefault accepts unquoted MySQL strings with spaces"));
        t.check(github.alexozk.database.migration.Column.sameDefault("NULL", null), l("sameDefault: NULL is no default"));
        t.check(github.alexozk.database.migration.Column.sameDefault("1", "true"), l("sameDefault: 1 is true (MySQL TINYINT)"));
        t.check(!github.alexozk.database.migration.Column.sameDefault("'a'", "'b'"), l("sameDefault tells different strings apart"));
        t.check(!github.alexozk.database.migration.Column.sameDefault("'0'", null), l("sameDefault tells a default from none"));
        t.check(!github.alexozk.database.migration.Column.sameDefault("''", null), l("sameDefault: an empty string is a default"));
    }

    private void typeAndFlagsTogether() throws Exception {
        Migration.migrate(db, AmountV1.class);
        insert("INSERT INTO mf_amounts (amount, created, updated) VALUES (5, ?, ?)");
        Migration.migrate(db, AmountV2.class);
        github.alexozk.database.migration.Column amount = column("mf_amounts", "amount");
        t.check(amount.isNotnull(), l("NOT NULL is applied together with a type change"));
        insert("INSERT INTO mf_amounts (created, updated) VALUES (?, ?)");
        JsonArray all = rows("SELECT amount FROM mf_amounts ORDER BY id");
        t.check(all.size() == 2 && "5".equals(text(all.get(0).getAsJsonObject(), "amount"))
                && "0".equals(text(all.get(1).getAsJsonObject(), "amount")),
                l("the converted row keeps its value and the new DEFAULT is used") + " " + all);
        github.alexozk.database.migration.Table again = db.migrate(AmountV2.class);
        t.check(again.getChangedColumns().length == 0 && again.getChangedFlagColumns().length == 0,
                l("after the type and flag change nothing is pending"));
    }

    // ------------------------------------------------------------------ indexes

    private boolean hasIndex(String table, String column, String index) throws Exception {
        github.alexozk.database.migration.Column found = column(table, column);
        return found != null && found.getExistingIndexes().stream().anyMatch(index::equalsIgnoreCase);
    }

    private void indexRemoval() throws Exception {
        Migration.migrate(db, IndexV1.class);
        db.tryExecuteVoid("CREATE INDEX manual_extra ON mf_idx (extra)");
        insert("INSERT INTO mf_idx (code, qty, label, title, extra, created, updated) VALUES ('a', 1, 'l', 't', 'e', ?, ?)");
        t.check(hasIndex("mf_idx", "code", "index_mf_idx_code") && hasIndex("mf_idx", "label", "label_custom"),
                l("the indexes of the first version exist"));

        github.alexozk.database.migration.Table pending = db.migrate(IndexV2.class);
        t.equal(String.join(",", pending.getRemovedIndexes().keySet()), "index_mf_idx_code",
                l("getRemovedIndexes lists only the indexes the migration created on columns the model no longer indexes"));
        t.equal(pending.getDropRemovedIndexesQueries().size(), 1, l("getDropRemovedIndexesQueries shows the statements"));
        Migration.migrate(db, IndexV2.class);
        t.check(!hasIndex("mf_idx", "code", "index_mf_idx_code"), l("an index removed from the model is dropped"));
        t.check(hasIndex("mf_idx", "qty", "index_mf_idx_qty") && hasIndex("mf_idx", "qty", "qty_custom"),
                l("a column still indexed under a new indexName keeps its old index and gets the new one"));
        t.check(hasIndex("mf_idx", "label", "label_custom"), l("an index with a custom name is left alone"));
        t.check(hasIndex("mf_idx", "extra", "manual_extra"), l("an index created by hand is left alone"));
        t.check(hasIndex("mf_idx", "title", "index_mf_idx_title"), l("an index still in the model is kept"));
        t.check(db.migrate(IndexV2.class).getDropRemovedIndexesQueries().isEmpty(), l("migrating again drops no index"));

        Migration.migrate(db, IndexV3.class);
        t.check(!hasIndex("mf_idx", "heading", "index_mf_idx_title"), l("the index of a renamed column that lost its index is dropped"));
        JsonArray kept = rows("SELECT code, heading FROM mf_idx");
        t.check(kept.size() == 1 && "t".equals(text(kept.get(0).getAsJsonObject(), "heading")), l("the rows are kept") + " " + kept);
        Migration.migrate(db, false, false, IndexV1.class);
        t.check(!hasIndex("mf_idx", "code", "index_mf_idx_code"), l("migrate(alterCols = false) creates no index"));
    }

    // ------------------------------------------------------------------ order

    @SafeVarargs
    private static List<Class<? extends Model>> list(Class<? extends Model>... models) {
        return new ArrayList<>(Arrays.asList(models));
    }

    private static int at(List<Class<? extends Model>> sorted, Class<? extends Model> model) {
        return sorted.indexOf(model);
    }

    private void sortByDependencies() throws Exception {
        List<Class<? extends Model>> sorted = Migration.sortByDependencies(list(GrandChild.class, Child.class, Parent.class));
        t.equal(sorted, list(Parent.class, Child.class, GrandChild.class), l("sortByDependencies reverses a reversed chain"));
        t.equal(Migration.sortByDependencies(list(Parent.class, Child.class, GrandChild.class)),
                list(Parent.class, Child.class, GrandChild.class), l("an ordered chain is kept as it is"));
        List<Class<? extends Model>> input = list(LooseOne.class, Child.class, LooseTwo.class, Parent.class);
        sorted = Migration.sortByDependencies(input);
        t.check(sorted.size() == 4 && at(sorted, LooseOne.class) < at(sorted, LooseTwo.class)
                && at(sorted, Parent.class) < at(sorted, Child.class),
                l("unrelated models keep their order and the parent comes first") + " " + sorted);
        t.equal(input, list(LooseOne.class, Child.class, LooseTwo.class, Parent.class), l("the given list is not changed"));
        t.equal(Migration.sortByDependencies(list(Child.class)), list(Child.class),
                l("a reference to a model not in the list does not hold the model back"));
        t.equal(Migration.sortByDependencies(list(Node.class, Parent.class)), list(Node.class, Parent.class),
                l("a reference to the model's own table is ignored"));
        t.equal(Migration.sortByDependencies(list(CycleB.class, CycleA.class)), list(CycleB.class, CycleA.class),
                l("models in a cycle keep the given order (no endless loop)"));
        t.equal(Migration.sortByDependencies(list(Child.class, Parent.class, Child.class)), list(Parent.class, Child.class),
                l("a model listed twice appears once"));
        t.equal(Migration.sortByDependencies(new ArrayList<>()).size(), 0, l("an empty list stays empty"));

        Migration.migrate(db, GrandChild.class, Child.class, Parent.class);
        t.check(db.hasTable("mf_parents") && db.hasTable("mf_children") && db.hasTable("mf_grandchildren"),
                l("a reversed chain of three models is created"));
        Migration.migrate(db, Node.class);
        insert("INSERT INTO mf_nodes (parent_id, created, updated) VALUES (NULL, ?, ?)");
        insert("INSERT INTO mf_nodes (parent_id, created, updated) VALUES (1, ?, ?)");
        t.check(fails(() -> insert("INSERT INTO mf_nodes (parent_id, created, updated) VALUES (99, ?, ?)")),
                l("a self reference is created and enforced"));
    }

    private void seedIsAtomic() throws Exception {
        List<Class<? extends Model>> models = list(GrandChild.class, Child.class, Parent.class);
        JsonObject broken = JsonParser.parseString("{\"mf_children\":[{\"parent_id\":1},{\"parent_id\":99}],"
                + "\"mf_parents\":[{\"id\":1,\"name\":\"ana\"}]}").getAsJsonObject();
        t.check(!SeederUtil.json(db, models, broken),
                l("a seed with a broken foreign key reports false"));
        t.equal(rows("SELECT id FROM mf_parents").size() + rows("SELECT id FROM mf_children").size(), 0,
                l("the failed seed leaves no row behind, not even the parents"));

        JsonArray single = JsonParser.parseString("[{\"parent_id\":null},{\"parent_id\":99}]").getAsJsonArray();
        t.check(!SeederUtil.json(db, Child.class, single), l("a single-model seed with a bad row reports false"));
        t.equal(rows("SELECT id FROM mf_children").size(), 0, l("the single-model seed is rolled back as a whole"));

        // the ids are kept: the parents get 10 and 20 even though the sequence would give 1 and 2
        JsonObject good = JsonParser.parseString("{\"mf_grandchildren\":[{\"child_id\":5}],"
                + "\"mf_children\":[{\"id\":5,\"parent_id\":20}],"
                + "\"mf_parents\":[{\"id\":10,\"name\":\"ana\"},{\"id\":20,\"name\":\"bia\"}],\"mf_other\":[{\"x\":1}]}")
                .getAsJsonObject();
        t.check(SeederUtil.json(db, models, good), l("a three-level seed in reverse order works"));
        t.equal(rows("SELECT id FROM mf_parents WHERE id IN (10, 20)").size(), 2, l("a seed keeps the ids given in the JSON"));
        t.equal(rows("SELECT id FROM mf_children WHERE id = 5 AND parent_id = 20").size(), 1,
                l("a child points at the parent by the id given in the seed"));
        t.equal(rows("SELECT id FROM mf_grandchildren WHERE child_id = 5").size(), 1,
                l("every level is seeded; keys of other tables are ignored"));
        Parent next = new Parent();
        next.setDatabase(db);
        next.name = "cris";
        next.tryInsert();
        t.check(next.getId() != null && next.getId() > 20, l("the next generated id comes after the seeded ids") + " " + next.getId());
        Child generated = new Child();
        generated.setDatabase(db);
        generated.parentId = 10L;
        generated.tryInsert();
        t.check(generated.getId() != null && generated.getId() > 5, l("ids of a child table also continue after the seed"));
        JsonArray mixed = JsonParser.parseString("[{\"name\":\"dani\"},{\"id\":50,\"name\":\"eva\"}]").getAsJsonArray();
        t.check(SeederUtil.json(db, Parent.class, mixed), l("rows with and without an id can be mixed"));
        t.check(rows("SELECT id FROM mf_parents WHERE name = 'dani'").get(0).getAsJsonObject().get("id").getAsLong() > 20
                && rows("SELECT id FROM mf_parents WHERE id = 50").size() == 1, l("a row without id gets a generated one"));

        java.io.PrintStream original = System.err;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        boolean seeded;
        System.setErr(new java.io.PrintStream(captured, true, "UTF-8"));
        try {
            JsonObject invalid = JsonParser.parseString("{\"mf_children\":[{\"parent_id\":\"abc\"}],"
                    + "\"mf_parents\":[{\"name\":\"fabi\"}]}").getAsJsonObject();
            seeded = SeederUtil.json(db, models, invalid);
        } finally {
            System.setErr(original);
        }
        String warning = captured.toString("UTF-8");
        t.check(seeded, l("a value of the wrong type does not stop the seed"));
        t.equal(rows("SELECT id FROM mf_children WHERE parent_id IS NULL").size(), 1, l("the value of the wrong type is stored as NULL"));
        t.check(warning.contains("WARNING") && warning.contains("mf_children") && warning.contains("parent_id")
                && warning.contains("\"abc\"") && warning.contains("Long"),
                l("the terminal gets a warning with the table, the column, the value and the expected type") + " " + warning.trim());
        t.check(!warning.contains("name"), l("valid values are not reported"));
    }

    private void dropCycle() throws Exception {
        Migration.drop(db, GrandChild.class, Parent.class, Child.class);
        t.check(!db.hasTable("mf_parents") && !db.hasTable("mf_children") && !db.hasTable("mf_grandchildren"),
                l("Migration.drop drops a chain with rows given in any order"));
        if (!sqlite) {
            return; // PostgreSQL cannot create two tables that reference each other without ALTER TABLE
        }
        Migration.migrate(db, CycleA.class, CycleB.class);
        insert("INSERT INTO mf_cycle_a (b_id, created, updated) VALUES (NULL, ?, ?)");
        insert("INSERT INTO mf_cycle_b (a_id, created, updated) VALUES (1, ?, ?)");
        db.tryExecuteUpdate("UPDATE mf_cycle_a SET b_id = 1");
        t.check(fails(() -> db.tryExecuteUpdate("DELETE FROM mf_cycle_a")), l("the cycle is enforced"));
        t.check(!fails(() -> Migration.drop(db, CycleA.class, CycleB.class)), l("Migration.drop drops tables that reference each other"));
        t.check(!db.hasTable("mf_cycle_a") && !db.hasTable("mf_cycle_b"), l("both tables of the cycle are gone"));
        t.equal(rows("PRAGMA foreign_keys").get(0).getAsJsonObject().get("foreign_keys").getAsInt(), 1,
                l("foreign keys are enforced again after the drop"));
    }
}
