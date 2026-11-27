package github.alexozk.database;

import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.util.Arrays;

/** Model CRUD through the annotated API: insert, update, refresh, delete, save, queries and ModelList. */
public final class ModelCrudTest {

    @Table("crud_products")
    public static class Product extends ModelSerial<Product> {

        @Column(value = "name", notnull = true)
        public String name;

        @Column("price")
        public Double price;

        @Column("stock")
        public Integer stock;

        @Column("category")
        public String category;

        public Product() {
        }

        public Product(Database database) {
            super(database);
        }
    }

    @Table("crud_settings")
    public static class Setting extends Model<Setting> {

        @Column(value = "setting_key", primary = true)
        public String key;

        @Column("setting_value")
        public String value;
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ModelCrudTest");
        SQLite db = TestKit.memory();
        try {
            Migration.migrate(db, Product.class, Setting.class);
            insert(t, db);
            read(t, db);
            update(t, db);
            refreshAndDelete(t, db);
            naturalKey(t, db);
            modelList(t, db);
            helpers(t, db);
        } finally {
            db.tryDisconnect();
        }
        t.done();
    }

    private static Product product(Database db, String name, double price, int stock, String category) throws Exception {
        Product product = new Product(db);
        product.name = name;
        product.price = price;
        product.stock = stock;
        product.category = category;
        product.tryInsert();
        return product;
    }

    private static void insert(TestKit t, SQLite db) throws Exception {
        Product keyboard = product(db, "Keyboard", 120.0, 10, "hardware");
        t.equal(keyboard.id, 1L, "tryInsert fills the serial id from generated keys");
        t.check(keyboard.created != null && keyboard.updated != null, "ModelSerial fills created/updated on insert");
        Product mouse = new Product(db);
        mouse.name = "Mouse";
        mouse.price = 50.0;
        mouse.stock = 25;
        mouse.category = "hardware";
        t.check(mouse.insert(), "insert() returns true on success");
        t.equal(mouse.id, 2L, "Second insert receives next id");
        product(db, "IDE License", 300.0, 0, "software");
        product(db, "Cable", 10.0, 100, null);
        t.equal(db.query(Product.class).tryCount(), 4L, "Inserted rows are visible through QueryModel.count");

        Product partial = new Product(db);
        partial.name = "Partial";
        partial.price = 99.0;
        partial.stock = 5;
        partial.tryInsert("name");
        Product stored = db.query(Product.class).where("name", "Partial").tryFirst();
        t.check(stored != null && stored.price == null && stored.stock == null,
                "insert(columns) writes only the requested columns");
        stored.tryDelete();

        Product invalid = new Product(db);
        invalid.price = 1.0;
        t.check(!invalid.insert(), "insert() returns false when the database rejects the row (NOT NULL)");
        t.equal(db.query(Product.class).tryCount(), 4L, "Rejected insert leaves no row behind");
    }

    private static void read(TestKit t, SQLite db) throws Exception {
        Product byId = db.query(Product.class).tryGet(2L);
        t.check(byId != null && "Mouse".equals(byId.name), "QueryModel.tryGet(id) maps the row");
        t.check(byId.getDatabase() == db, "Mapped models keep the database reference");
        t.equal(db.query(Product.class).get(999L), null, "get(id) returns null for missing rows");
        ModelList<Product> hardware = db.query(Product.class).where("category", "hardware").orderByDesc("price").tryGet();
        t.equal(hardware.size(), 2, "where + tryGet returns a ModelList");
        t.equal(hardware.get(0).name, "Keyboard", "orderByDesc sorts the mapped list");
        t.equal(db.query(Product.class).isNull("category").tryFirst().name, "Cable", "isNull filter on models");
        t.equal(db.query(Product.class).where("price", ">", 100).tryCount(), 2L, "Operator filter + count");
        // Distinct semantics are covered by KnownBugsTest (BUG-06).
        t.equal(db.query(Product.class).tryCountDistinct("not_a_column"), -1L, "countDistinct rejects unknown model columns");
        ModelList<Product> page = db.query(Product.class).orderByAsc("id").limit(1, 2).tryGet();
        t.equal(page.getIds(), new Long[]{2L, 3L}, "limit(offset, limit) pages the mapped list");
        t.equal(Model.query(Product.class, db).where("name", "Cable").tryFirst().stock, 100, "Model.query(class, db)");
        t.check(new Product(db).checkIfExist("name", "Mouse"), "checkIfExist(true)");
        t.check(!new Product(db).checkIfExist("name", "Nope"), "checkIfExist(false)");
        t.equal(new Product(db).countIfExist("category", "hardware"), 2L, "countIfExist");
        t.equal(new Product(db).count(), 4L, "Model.count()");
    }

    private static void update(TestKit t, SQLite db) throws Exception {
        Product mouse = db.query(Product.class).tryGet(2L);
        java.sql.Timestamp before = mouse.updated;
        Thread.sleep(5);
        mouse.price = 55.5;
        t.check(mouse.tryUpdate(), "tryUpdate returns true when a row changes");
        t.check(mouse.updated != null && mouse.updated.after(before), "ModelSerial refreshes updated on update");
        t.equal(db.query(Product.class).tryGet(2L).price, 55.5, "Updated value is persisted");

        mouse.price = 1.0;
        mouse.stock = 1;
        t.check(mouse.update("stock"), "update(columns) succeeds");
        Product stored = db.query(Product.class).tryGet(2L);
        t.check(stored.stock == 1 && stored.price == 55.5, "update(columns) writes only the requested columns");

        Product ghost = new Product(db);
        ghost.id = 999L;
        ghost.name = "Ghost";
        t.check(!ghost.update(), "update() returns false when no row matches");
        Product noId = new Product(db);
        noId.name = "No id";
        t.check(!noId.update(), "ModelSerial.update() returns false without id");
        t.check(ghost.trySave() && ghost.id != null && ghost.id != 999L, "trySave inserts when update affects no row");
        ghost.name = "Ghost 2";
        t.check(ghost.trySave(), "trySave updates an existing row");
        t.equal(db.query(Product.class).tryGet(ghost.id).name, "Ghost 2", "trySave persisted the update");
        ghost.tryDelete();
    }

    private static void refreshAndDelete(TestKit t, SQLite db) throws Exception {
        Product cable = db.query(Product.class).where("name", "Cable").tryFirst();
        db.tryExecuteUpdate("UPDATE crud_products SET stock = ?, category = ? WHERE id = ?", 42, "misc", cable.id);
        cable.tryRefresh();
        t.check(cable.stock == 42 && "misc".equals(cable.category), "tryRefresh reloads every column");
        db.tryExecuteUpdate("UPDATE crud_products SET stock = ?, category = ? WHERE id = ?", 7, "other", cable.id);
        t.check(cable.refresh("stock"), "refresh(columns) returns true");
        t.equal(cable.stock, 7, "refresh(columns) reloads the requested column");
        // "Only the requested columns" is covered by KnownBugsTest (BUG-08).

        t.check(cable.delete(), "delete() returns true when the row is removed");
        t.equal(db.query(Product.class).where("id", cable.id).tryCount(), 0L, "Deleted row is gone");
        t.check(!cable.delete(), "delete() returns false when the row no longer exists");
    }

    private static void naturalKey(TestKit t, SQLite db) throws Exception {
        Setting theme = new Setting();
        theme.setDatabase(db);
        theme.key = "theme";
        theme.value = "dark";
        theme.tryInsert();
        Setting stored = db.query(Setting.class).where("setting_key", "theme").tryFirst();
        t.check(stored != null && "dark".equals(stored.value), "Non-serial primary key is inserted");
        stored.value = "light";
        t.check(stored.tryUpdate(), "Update by non-serial primary key");
        t.equal(db.query(Setting.class).where("setting_key", "theme").tryFirst().value, "light", "Natural key update persisted");
        t.check(stored.tryDelete(), "Delete by non-serial primary key");
    }

    private static void modelList(TestKit t, SQLite db) throws Exception {
        ModelList<Product> all = db.query(Product.class).orderByAsc("id").tryGet();
        t.equal(all.getIds(), new Long[]{1L, 2L, 3L}, "ModelList.getIds");
        t.equal(Arrays.asList(all.getColumn(String.class, "name")), Arrays.asList("Keyboard", "Mouse", "IDE License"),
                "ModelList.getColumn");
        t.equal(all.getColumnAsList(Double.class, "price").get(0), 120.0, "ModelList.getColumnAsList");
        t.equal(all.toJson("name").get(1).getAsJsonObject().keySet().toString(), "[name]", "ModelList.toJson(columns)");
        t.equal(all.toArray().length, 3, "ModelList.toArray keeps the model type");
        t.check(all.toArray() instanceof Product[], "ModelList.toArray returns Product[]");
        t.check(ModelList.fromArray(new Product[]{all.get(0)}).size() == 1, "ModelList.fromArray");
        for (Product product : all) {
            product.stock = product.stock + 1000;
        }
        all.save();
        t.equal(db.query(Product.class).where("stock", ">=", 1000).tryCount(), 3L, "ModelList.save updates every row");
        all.delete();
        t.equal(db.query(Product.class).tryCount(), 0L, "ModelList.delete removes every row");
    }

    private static void helpers(TestKit t, SQLite db) throws Exception {
        Product original = new Product(db);
        original.id = 77L;
        original.name = "Original";
        original.price = 3.0;
        Product copy = original.clone();
        t.check(copy != original && copy.id == 77L && "Original".equals(copy.name) && copy.getDatabase() == db,
                "clone() copies columns and database");
        copy.name = "Changed";
        t.equal(original.name, "Original", "clone() is independent");
        t.check(copy.equals(original), "ModelSerial.equals compares ids");
        t.check(!copy.equalsMemoryReference(original), "equalsMemoryReference compares references");
        t.equal(original.table(), "crud_products", "table() reads @Table");
        t.check(Arrays.asList(original.columns()).contains("\"crud_products\".\"name\""), "columns() returns quoted names");
        t.equal(original.getPrimaryColumns().length, 1, "getPrimaryColumns");
        Product created = Model.newInstance(Product.class, db);
        t.check(created != null && created.getDatabase() == db, "Model.newInstance(class, db) uses the database constructor");
        Model.DEFAULT_DATABASE = db;
        try {
            t.check(new Product().getDatabase() == db, "Model.DEFAULT_DATABASE is used by new instances");
            t.equal(Model.query(Product.class).tryCount(), 0L, "Model.query(class) uses DEFAULT_DATABASE");
        } finally {
            Model.DEFAULT_DATABASE = null;
        }
    }
}
