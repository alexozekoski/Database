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
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

/** Fluent Table builder, update() result codes, column add/keep, data export and JSON seeders. */
public final class MigrationSchemaTest {

    @Table("schema_books")
    public static class BookV1 extends ModelSerial<BookV1> {

        @Column("title")
        public String title;

        @Column("legacy_code")
        public String legacyCode;
    }

    @Table("schema_books")
    public static class BookV2 extends ModelSerial<BookV2> {

        @Column("title")
        public String title;

        @Column("pages")
        public Integer pages;
    }

    @Table("schema_authors")
    public static class Author extends ModelSerial<Author> {

        @Column("name")
        public String name;

        @Column("country")
        public String country;
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("MigrationSchemaTest");
        SQLite db = TestKit.memory();
        try {
            builder(t, db);
            export(t, db);
            evolve(t, db);
            seeders(t, db);
        } finally {
            db.tryDisconnect();
        }
        t.done();
    }

    private static void builder(TestKit t, SQLite db) throws Exception {
        github.alexozk.database.migration.Table table = db.table("builder_items");
        t.check(!table.exists(), "New Table does not exist yet");
        table.serialID();
        table.string("name", 80).notnull();
        table.text("bio");
        table.booleano("active").defaultValue("1");
        table.integer("qty").notnull().defaultValue("0");
        table.decimal("price", 10, 2);
        table.date("born");
        table.datetime("seen");
        table.character("grade");
        table.string("code").unique();
        String create = table.getCreateQuery();
        t.check(create.startsWith("CREATE TABLE \"builder_items\""), "getCreateQuery uses the dialect");
        t.check(create.contains("\"name\" VARCHAR(80) NOT NULL"), "string(name, size).notnull()");
        t.check(create.contains("\"id\" INTEGER PRIMARY KEY AUTOINCREMENT"), "serialID() on SQLite");
        t.check(create.contains("\"qty\" INTEGER NOT NULL DEFAULT 0"), "defaultValue()");
        t.check(create.contains("\"code\" VARCHAR(255) UNIQUE"), "unique()");
        t.equal(table.update(true, true, true), 'C', "update() returns 'C' when the table is created");
        t.check(table.exists() && db.hasTable("builder_items"), "Table exists after create");
        t.equal(db.table("builder_items").update(false, false, false), 'A', "update() returns 'A' for an existing table");
        t.equal(db.table("never_created").update(false, true, true), '0', "update(create=false) returns '0' for a missing table");
        t.check(!db.hasTable("never_created"), "update(create=false) does not create the table");

        db.tryExecuteUpdate("INSERT INTO builder_items (name, code) VALUES (?, ?)", "First", "A1");
        JsonObject row = db.executeAsJson("SELECT id, active, qty FROM builder_items").get(0).getAsJsonObject();
        t.check(row.get("id").getAsInt() == 1 && row.get("active").getAsInt() == 1 && row.get("qty").getAsInt() == 0,
                "AUTOINCREMENT and DEFAULT values are applied");
        t.rejects(SQLException.class, () -> db.tryExecuteUpdate("INSERT INTO builder_items (name, code) VALUES (?, ?)", "Dup", "A1"),
                "UNIQUE constraint is enforced");
        t.rejects(SQLException.class, () -> db.tryExecuteUpdate("INSERT INTO builder_items (code) VALUES (?)", "B2"),
                "NOT NULL constraint is enforced");
        t.equal(db.getColumns("builder_items").length, 10, "All declared columns were created");
    }

    private static void export(TestKit t, SQLite db) throws Exception {
        db.tryExecuteVoid("CREATE TABLE export_src (id INTEGER, name TEXT, score REAL, flag INTEGER)");
        db.tryExecuteUpdate("INSERT INTO export_src VALUES (?, ?, ?, ?)", 1, "O'Brien", 1.5, 1);
        db.tryExecuteUpdate("INSERT INTO export_src VALUES (?, ?, ?, ?)", 2, null, -3, 0);
        github.alexozk.database.migration.Table source = db.table("export_src");
        t.equal(source.getAllRow().size(), 2, "getAllRow returns every row");
        t.equal(source.getAllData().getAsJsonArray("head").size(), 4, "getAllData returns head and body");
        String insert = source.getInsertSql();
        t.check(insert.contains("'O''Brien'"), "getInsertSql escapes single quotes");
        t.check(insert.contains("null"), "getInsertSql writes NULL values");
        db.tryExecuteVoid("CREATE TABLE export_copy (id INTEGER, name TEXT, score REAL, flag INTEGER)");
        db.tryExecuteUpdate(insert.replace("\"export_src\"", "\"export_copy\""));
        t.equal(db.executeAsJson("SELECT * FROM export_copy ORDER BY id"), db.executeAsJson("SELECT * FROM export_src ORDER BY id"),
                "getInsertSql round-trips the data");
        t.equal(db.table("empty_table_check").getInsertSql(), null, "getInsertSql returns null when the table is missing/empty");
        t.check(source.dropTable() && !db.hasTable("export_src"), "Table.dropTable");
    }

    private static boolean hasColumn(Database db, String table, String column) throws Exception {
        for (github.alexozk.database.migration.Column c : db.getColumns(table)) {
            if (c.getName().equals(column)) {
                return true;
            }
        }
        return false;
    }

    private static void evolve(TestKit t, SQLite db) throws Exception {
        Migration.migrate(db, BookV1.class);
        db.tryExecuteUpdate("INSERT INTO schema_books (title, legacy_code, created, updated) VALUES (?, ?, 0, 0)", "Dom Casmurro", "X1");
        Migration.migrate(db, false, false, BookV2.class);
        t.check(!hasColumn(db, "schema_books", "pages"), "alterCols=false does not add columns");
        t.check(hasColumn(db, "schema_books", "legacy_code"), "dropCols=false keeps removed fields");
        github.alexozk.database.migration.Table pending = db.migrate(BookV2.class);
        t.equal(pending.getNonExistentColumns().length, 1, "Pending migration lists the new column");
        t.equal(pending.getDeletedColumns().length, 1, "Pending migration lists the removed column");
        t.check(pending.getDropColumnsQuery().contains("legacy_code"), "getDropColumnsQuery targets the removed column");
        Migration.migrate(db, true, false, BookV2.class);
        t.check(hasColumn(db, "schema_books", "pages"), "alterCols=true adds new columns");
        t.check(hasColumn(db, "schema_books", "legacy_code"), "dropCols=false still keeps the old column");
        BookV2 book = db.query(BookV2.class).tryFirst();
        t.check(book != null && "Dom Casmurro".equals(book.title) && book.pages == null, "Existing rows survive the migration");
        Migration.migrate(db, BookV2.class);
        t.check(!hasColumn(db, "schema_books", "legacy_code"), "dropCols=true removes fields deleted from the model (SQLite >= 3.35)");
        BookV2 afterDrop = db.query(BookV2.class).tryFirst();
        t.check(afterDrop != null && "Dom Casmurro".equals(afterDrop.title), "Dropping a column keeps the remaining data");

        db.createTableIfNotExist(Author.class);
        t.check(db.hasTable("schema_authors"), "createTableIfNotExist creates a missing table");
        db.tryExecuteUpdate("INSERT INTO schema_authors (name, created, updated) VALUES (?, 0, 0)", "Machado");
        db.createTableIfNotExist(Author.class);
        t.equal(db.query(Author.class).tryCount(), 1L, "createTableIfNotExist leaves an existing table untouched");
        t.equal(Model.newInstance(Author.class, db).migrate().getName(), "schema_authors", "Model.migrate() targets @Table");
    }

    private static void seeders(TestKit t, SQLite db) throws Exception {
        JsonArray authors = JsonParser.parseString("[{\"name\":\"Clarice\",\"country\":\"BR\"},{\"name\":\"Pessoa\",\"country\":\"PT\"}]")
                .getAsJsonArray();
        t.check(SeederUtil.json(db, (Class) Author.class, authors), "SeederUtil.json(class, JsonArray)");
        t.equal(db.query(Author.class).where("country", "BR").tryCount(), 1L, "Seeded rows are inserted");

        List<Class<? extends Model>> models = Arrays.asList(Author.class, BookV2.class);
        JsonObject data = JsonParser.parseString("{\"schema_authors\":[{\"name\":\"Borges\",\"country\":\"AR\"}],"
                + "\"schema_books\":[{\"title\":\"Ficciones\",\"pages\":200}],\"unknown_table\":[{\"x\":1}]}").getAsJsonObject();
        t.check(SeederUtil.json(db, models, data), "SeederUtil.json(models, JsonObject) by table name");
        t.equal(db.query(Author.class).tryCount(), 4L, "Multi-table seeder inserted authors");
        t.equal(db.query(BookV2.class).where("title", "Ficciones").tryFirst().pages, 200, "Multi-table seeder inserted books");

        File file = TestKit.tempFile("seed", ".json");
        Files.write(file.toPath(), "{\"schema_authors\":[{\"name\":\"Saramago\",\"country\":\"PT\"}]}".getBytes(StandardCharsets.UTF_8));
        t.check(SeederUtil.json(db, models, file), "SeederUtil.json(models, File)");
        t.equal(db.query(Author.class).where("country", "PT").tryCount(), 2L, "File seeder inserted rows");
        t.check(SeederUtil.json(db, models, new java.io.ByteArrayInputStream(
                "{\"schema_authors\":[{\"name\":\"Mia Couto\",\"country\":\"MZ\"}]}".getBytes(StandardCharsets.UTF_8))),
                "SeederUtil.json(models, InputStream)");
        t.equal(db.query(Author.class).where("country", "MZ").tryCount(), 1L, "Stream seeder inserted rows");
        t.check(!SeederUtil.json(db, models, new File(file.getParentFile(), "missing-" + System.nanoTime() + ".json")),
                "Missing seed file returns false");
    }
}
