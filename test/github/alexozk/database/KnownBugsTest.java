package github.alexozk.database;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.dialect.MySQLDialect;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.migration.SeederUtil;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelListenerAdapter;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.model.cast.CastUtil;
import github.alexozk.database.validation.Invalid;
import github.alexozk.database.validation.primitive.ValidationDouble;
import github.alexozk.database.validation.primitive.ValidationLong;
import github.alexozk.database.validation.primitive.ValidationString;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/**
 * Regression checks for the defects found while writing the test suite and
 * fixed in {@code src/} (November 2026).
 *
 * <p>
 * Every check asserts the <b>expected</b> behaviour; the text in parentheses
 * records the original cause, so a failure points straight at the code that
 * regressed. Each check is isolated: an exception is reported as a failure of
 * that check only. BUG-21 (DROP COLUMN on SQLite, fixed by sqlite-jdbc
 * 3.54.1.0) lives in MigrationSchemaTest.</p>
 */
public final class KnownBugsTest {

    public enum Status {
        ACTIVE, BLOCKED
    }

    @Table("bug_items")
    public static class Item extends ModelSerial<Item> {

        @Column("name")
        public String name;

        @Column("category")
        public String category;

        @Column("payload")
        public byte[] payload;

        @Column("status")
        public Status status;
    }

    public static class Rules extends Model<Rules> {

        @Column("delta")
        @ValidationDouble(max = 10)
        public Double delta;

        @Column("role")
        @ValidationString(value = {"admin", "user"})
        public String role;

        @Column("size")
        @ValidationLong(minVolume = "1k")
        public Long size;
    }

    private static TestKit t;

    public static void main(String[] args) throws Exception {
        t = new TestKit("KnownBugsTest");
        File file = TestKit.tempFile("known-bugs", ".db");
        SQLite db = TestKit.file(file);
        SQLite observer = TestKit.file(file);
        try {
            Migration.migrate(db, Item.class);
            transactions(db, observer);
            synchronizedModels(file);
            jsonQueries(db);
            modelApi(db);
            casts(db);
            listeners(db);
            infrastructure(db, file);
            validation();
        } finally {
            TestKit.quietly(observer::tryDisconnect);
            TestKit.quietly(db::tryDisconnect);
        }
        t.done();
    }

    private static void bug(String id, String description, Callable<Boolean> check) {
        try {
            t.check(Boolean.TRUE.equals(check.call()), "[" + id + "] " + description);
        } catch (Throwable error) {
            t.check(false, "[" + id + "] " + description + " | " + error.getClass().getSimpleName() + ": " + error.getMessage());
        }
    }

    private static Item item(Database db, String name, String category) throws Exception {
        Item item = new Item();
        item.setDatabase(db);
        item.name = name;
        item.category = category;
        item.tryInsert();
        return item;
    }

    private static long count(Database db, String where) {
        return db.executeAsJson("SELECT COUNT(*) AS total FROM bug_items WHERE " + where).get(0).getAsJsonObject().get("total").getAsLong();
    }

    private static void transactions(SQLite db, SQLite observer) {
        bug("BUG-01", "Model.insert inside executeTransaction is rolled back when the transaction fails "
                + "(nested executeTransaction commits the outer transaction early)", () -> {
            try {
                db.executeTransaction(tx -> {
                    item(tx, "tx-model", "tx");
                    throw new IllegalStateException("rollback");
                });
            } catch (IllegalStateException expected) {
                // expected
            }
            boolean rolledBack = count(observer, "category = 'tx'") == 0;
            db.tryExecuteUpdate("DELETE FROM bug_items WHERE category = ?", "tx");
            return rolledBack;
        });
    }

    private static void synchronizedModels(File file) {
        bug("BUG-02", "Model.insert works through SynchronizedDatabase/pools on SQLite "
                + "(SynchronizedDatabase.getJdbc() returns null -> NPE in ModelUtil.fill)", () -> {
            SynchronizedDatabase shared = new SynchronizedDatabase(new SQLite(file));
            shared.tryConnect();
            try {
                Item item = item(shared, "sync", "sync");
                return item.id != null;
            } finally {
                shared.tryDisconnect();
            }
        });
    }

    private static void jsonQueries(SQLite db) throws Exception {
        item(db, "Alpha", "red");
        item(db, "Beta", "blue");
        item(db, "Gamma", null);
        bug("BUG-03", "QueryModel.query(JSON array) renders IN (?, ?) "
                + "(stackJsonArray passes the List as a single whereInValues argument)", ()
                -> db.query(Item.class).query(JsonParser.parseString("{\"where\":{\"name\":[\"Alpha\",\"Beta\"]}}").getAsJsonObject()).tryCount() == 2);
        bug("BUG-04", "QueryModel.query(JSON) never applies an invalid operator, and no longer drops it silently: it is left out"
                + " with a warning", () -> {
            java.io.PrintStream original = System.err;
            java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
            System.setErr(new java.io.PrintStream(captured, true, "UTF-8"));
            String sql;
            try {
                sql = db.query(Item.class).query(JsonParser.parseString(
                        "{\"where\":{\"name\":{\"= 1 OR 1=1 --\":\"x\"}}}").getAsJsonObject()).toString();
            } finally {
                System.setErr(original);
            }
            return !sql.contains("1=1") && captured.toString("UTF-8").contains("not accepted");
        });
        bug("BUG-05", "QueryModel with a partial select (JSON 'select') maps rows into models "
                + "(ModelUtil.fill reads every column -> 'no such column')", ()
                -> {
            ModelList<Item> rows = db.query(Item.class)
                    .query(JsonParser.parseString("{\"select\":[\"name\"],\"where\":{\"category\":\"red\"}}").getAsJsonObject())
                    .tryGet();
            return rows.size() == 1 && "Alpha".equals(rows.get(0).name);
        });
        db.tryExecuteVoid("CREATE TABLE bug_distinct (color TEXT)");
        db.tryExecuteUpdate("INSERT INTO bug_distinct (color) VALUES ('red'), ('red'), ('blue'), (NULL)");
        bug("BUG-06", "countDistinct counts distinct values (renders DISTINCT count(col) instead of count(DISTINCT col))", ()
                -> db.query().table("bug_distinct").tryCountDistinct("color") == 2);
    }

    private static void modelApi(SQLite db) throws Exception {
        bug("BUG-07", "Model.save() returns true after inserting a new row", () -> {
            Item fresh = new Item();
            fresh.setDatabase(db);
            fresh.name = "saved";
            boolean result = fresh.save();
            return result && fresh.id != null;
        });
        bug("BUG-08", "Model.refresh(columns) reloads only the requested columns", () -> {
            Item alpha = db.query(Item.class).where("name", "Alpha").tryFirst();
            db.tryExecuteUpdate("UPDATE bug_items SET name = ?, category = ? WHERE id = ?", "Alpha!", "green", alpha.id);
            alpha.tryRefresh("name");
            boolean ok = "Alpha!".equals(alpha.name) && "red".equals(alpha.category);
            db.tryExecuteUpdate("UPDATE bug_items SET name = ?, category = ? WHERE id = ?", "Alpha", "red", alpha.id);
            return ok;
        });
        bug("BUG-09", "QueryModel.get(ModelList) refreshes the models already in the list", () -> {
            ModelList<Item> list = db.query(Item.class).where("category", "blue").tryGet();
            db.tryExecuteUpdate("UPDATE bug_items SET name = ? WHERE category = ?", "Beta 2", "blue");
            db.query(Item.class).where("category", "blue").tryGet(list);
            boolean ok = list.size() == 1 && "Beta 2".equals(list.get(0).name);
            db.tryExecuteUpdate("UPDATE bug_items SET name = ? WHERE category = ?", "Beta", "blue");
            return ok;
        });
    }

    private static void casts(SQLite db) throws Exception {
        Item binary = item(db, "binary", "bin");
        binary.payload = new byte[]{1, 2, 3, 4};
        binary.tryUpdate();
        bug("BUG-10", "byte[] model fields are read back from BLOB columns (CastByte.sqlToFieldArray returns new byte[1])", () -> {
            Item read = db.query(Item.class).tryGet(binary.id);
            return java.util.Arrays.equals(read.payload, binary.payload);
        });
        bug("BUG-11", "NULL BLOB is read back as null (currently new byte[1])", ()
                -> db.query(Item.class).where("name", "Alpha").tryFirst().payload == null);
        bug("BUG-12", "Enum fields appear in toJson() (CastEnum.fieldToJson casts the enum to String)", () -> {
            Item item = new Item();
            item.status = Status.BLOCKED;
            JsonObject json = item.toJson();
            return json.has("status") && "BLOCKED".equals(json.get("status").getAsString());
        });
        bug("BUG-13", "CastUtil.sqlToJson(Boolean) returns a JSON boolean (casts Boolean to Number; affects "
                + "tryExecuteReturnigGeneratedKeysAsJson on PostgreSQL rows with booleans)", ()
                -> CastUtil.sqlToJson(Boolean.TRUE).getAsBoolean());
        bug("BUG-14", "CastUtil.toTimestamp/toDate/toDateUtil accept Integer epoch values (cast Number to Long)", ()
                -> CastUtil.toTimestamp(1000).getTime() == 1000 && CastUtil.toDate(1000).getTime() == 1000
                && CastUtil.toDateUtil(1000).getTime() == 1000);
    }

    private static void listeners(SQLite db) throws Exception {
        List<String> events = new ArrayList<>();
        ModelListenerAdapter<Item> listener = new ModelListenerAdapter<Item>() {
            @Override
            public void onRefresh(Item model, String[] columns) {
                events.add("onRefresh");
            }

            @Override
            public void afterRefresh(Item model, String[] columns) {
                events.add("afterRefresh");
            }
        };
        Model.addListener(Item.class, listener);
        try {
            Item alpha = db.query(Item.class).where("name", "Alpha").tryFirst();
            alpha.tryRefresh();
            bug("BUG-15", "Global listeners receive onRefresh before afterRefresh (executeOnRefesh calls afterRefresh)", ()
                    -> events.equals(java.util.Arrays.asList("onRefresh", "afterRefresh")));
        } finally {
            Model.removeListener(Item.class, listener);
        }
        bug("BUG-16", "Database.DEFAULT_LISTENER receives executed queries (printQuery is never called)", () -> {
            List<String> queries = new ArrayList<>();
            Database.DEFAULT_LISTENER = (query, database) -> queries.add(query);
            try {
                db.executeAsJson("SELECT 1");
                return !queries.isEmpty();
            } finally {
                Database.DEFAULT_LISTENER = null;
            }
        });
    }

    private static void infrastructure(SQLite db, File file) {
        bug("BUG-17", "PoolDynamicDatabase survives a failed connection (null entry -> NPE on the next allocation)", () -> {
            JsonObject broken = new JsonObject();
            broken.addProperty("jdbc", SQLite.JDBC);
            broken.addProperty("database", new File(file.getParentFile(), "missing-" + System.nanoTime() + "/x.db").getPath());
            PoolDynamicDatabase pool = new PoolDynamicDatabase("broken", 0, 2, broken);
            pool.allocateNextDatabase();
            return pool.allocateNextDatabase() == null;
        });
        bug("BUG-18", "SeederUtil.json(db, class, InputStream) seeds rows (parses the whole 10 MB buffer, NULs included)", () -> {
            long before = count(db, "category = 'seed'");
            boolean ok = SeederUtil.json(db, (Class) Item.class,
                    new ByteArrayInputStream("[{\"name\":\"seeded\",\"category\":\"seed\"}]".getBytes(StandardCharsets.UTF_8)));
            return ok && count(db, "category = 'seed'") == before + 1;
        });
        bug("BUG-19", "SQLite connect(true) opens a read-only connection (sqlite-jdbc rejects setReadOnly after open)", () -> {
            SQLite readOnly = new SQLite(file);
            try {
                return readOnly.connect(true) && readOnly.isReadOnly();
            } finally {
                readOnly.disconnect();
            }
        });
        bug("BUG-20", "migration.Column.createRow quotes identifiers with the dialect (MySQL needs backticks)", ()
                -> new github.alexozk.database.migration.Column("name", "VARCHAR(10)", new MySQLDialect(), false)
                        .createRow().startsWith("`name`"));
    }

    private static void validation() {
        bug("BUG-22", "@ValidationDouble without min accepts 0 and negative values (default min is Double.MIN_VALUE)", () -> {
            Rules rules = new Rules();
            rules.delta = -1.0;
            JsonObject negative = rules.validate("delta");
            rules.delta = 0.0;
            return negative == null && rules.validate("delta") == null;
        });
        bug("BUG-23", "Invalid codes: NOT_EXISTS uses CODE_NOT_EXISTS and ValidationLong(minVolume) uses CODE_MIN_VALUE", () -> {
            Rules rules = new Rules();
            rules.role = "guest";
            rules.size = 10L;
            JsonObject errors = rules.validate();
            return Invalid.NOT_EXISTS.getCode() == Invalid.CODE_NOT_EXISTS
                    && errors.getAsJsonArray("role").get(0).getAsJsonObject().get("code").getAsInt() == Invalid.CODE_NOT_EXISTS
                    && errors.getAsJsonArray("size").get(0).getAsJsonObject().get("code").getAsInt() == Invalid.CODE_MIN_VALUE;
        });
    }
}
