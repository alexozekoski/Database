package github.alexozk.database;

import com.google.gson.JsonArray;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.query.Query;
import java.util.ArrayList;
import java.util.List;

/**
 * General features still without a test: transactions started from a model (with and without an error callback),
 * statements without results that take parameters, cutting strings to their column size, {@code selectAs},
 * parentheses in WHERE, creating and dropping databases, and the next value of a sequence.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class GeneralAreasTest {

    @Table("ga_notes")
    public static class Note extends ModelSerial<Note> {

        @Column(value = "title", varchar = 5) public String title;
        @Column(value = "body", text = true) public String body;
        @Column("plain") public String plain;
        @Column(value = "zero", varchar = 0) public String zero;
        @Column("rank") public Integer rank;

        public Note() {
        }

        public Note(Database database) {
            super(database);
        }
    }

    private final TestKit t;
    private final Database db;
    private final String target;

    private GeneralAreasTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("GeneralAreasTest " + target);
        Database db = TestKit.open(args);
        GeneralAreasTest test = new GeneralAreasTest(t, db, target);
        try {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ga_notes"));
            Migration.migrate(db, Note.class);
            test.modelTransactions();
            test.voidStatements();
            test.stringSizes();
            test.selectAs();
            test.parentheses();
            test.databases();
            test.sequences();
        } finally {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ga_notes"));
            db.tryDisconnect();
        }
        t.done();
    }

    private String l(String text) {
        return target + " " + text;
    }

    private Note note(String title, int rank) {
        Note note = new Note(db);
        note.title = title;
        note.rank = rank;
        return note;
    }

    private long count() throws Exception {
        return db.query(Note.class).tryCount();
    }

    // ------------------------------------------------------------------ transactions from a model

    private void modelTransactions() throws Exception {
        Note anchor = new Note(db);
        anchor.executeTransaction(d -> {
            note("a", 1).tryInsert();
            note("b", 2).tryInsert();
        });
        t.equal(count(), 2L, l("Model.executeTransaction commits the block"));
        try {
            anchor.executeTransaction(d -> {
                note("c", 3).tryInsert();
                throw new IllegalStateException("stop");
            });
            t.check(false, l("Model.executeTransaction rethrows the error"));
        } catch (IllegalStateException expected) {
            t.check(true, l("Model.executeTransaction rethrows the error"));
        }
        t.equal(count(), 2L, l("Model.executeTransaction rolls the block back"));
        List<Exception> errors = new ArrayList<>();
        anchor.executeTransaction(d -> {
            note("d", 4).tryInsert();
            throw new IllegalStateException("callback");
        }, errors::add);
        t.check(errors.size() == 1 && "callback".equals(errors.get(0).getMessage()), l("the error callback receives the error"));
        t.equal(count(), 2L, l("the callback variant also rolls back"));
        anchor.executeTransaction(d -> {
            note("e", 5).tryInsert();
            d.executeTransaction(inner -> note("f", 6).tryInsert());
        }, errors::add);
        t.equal(count(), 4L, l("a nested transaction joins the outer one and commits with it"));
    }

    // ------------------------------------------------------------------ statements without results

    private void voidStatements() throws Exception {
        t.succeeds(() -> db.tryExecuteVoid("UPDATE ga_notes SET rank = ? WHERE title = ?", 10, "a"),
                l("tryExecuteVoid binds its parameters"));
        t.equal(db.query(Note.class).where("rank", 10).tryCount(), 1L, l("the parameterized statement ran"));
        t.check(!db.executeVoid("UPDATE ga_notes SET rank = ? WHERE title = ?", 11, "b")
                && db.query(Note.class).where("rank", 11).tryCount() == 1L,
                l("executeVoid with parameters runs an UPDATE (and returns false: no result set, as documented)"));
        t.check(db.executeVoid("SELECT title FROM ga_notes WHERE title = ?", "b"), l("executeVoid returns true for a SELECT"));
        t.check(!db.executeVoid("UPDATE ga_missing SET rank = ?", 1), l("executeVoid with parameters returns false on error"));
        t.check(!db.executeVoid("UPDATE ga_notes SET rank = ? WHERE title = ?", 1), l("executeVoid with a missing parameter returns false"));
        t.equal(count(), 4L, l("the connection is usable after the failures"));
    }

    // ------------------------------------------------------------------ cutOffStringLength

    private void stringSizes() {
        String longText = "abcdefghijklmnopqrstuvwxyz".repeat(12); // 312 characters
        Note note = new Note(db);
        note.title = "abcdefgh";
        note.body = longText;
        note.plain = longText;
        note.zero = "keep me";
        note.cutOffStringLength();
        t.equal(note.title, "abcde", l("cutOffStringLength cuts to varchar"));
        t.equal(note.body, longText, l("cutOffStringLength keeps text columns whole"));
        t.equal(note.plain.length(), Model.DEFAULT_VARCHAR_SIZE, l("cutOffStringLength cuts to the default size"));
        t.equal(note.zero, "keep me", l("varchar = 0 means the default size (as in the column type), not an empty string"));
        Note zero = new Note(db);
        zero.zero = longText;
        zero.cutOffStringLength();
        t.equal(zero.zero.length(), Model.DEFAULT_VARCHAR_SIZE, l("varchar = 0 cuts to the default size, like a plain column"));
        Note valid = new Note(db);
        valid.zero = "keep me";
        t.check(valid.validate() == null || !valid.validate().toString().contains("zero"),
                l("varchar = 0 does not make every non-empty value invalid"));
        Note only = new Note(db);
        only.title = "abcdefgh";
        only.plain = longText;
        only.cutOffStringLength("title");
        t.check("abcde".equals(only.title) && only.plain.length() == longText.length(), l("cutOffStringLength(columns) cuts only those"));
    }

    // ------------------------------------------------------------------ selectAs

    private void selectAs() throws Exception {
        JsonArray rows = db.query().table("ga_notes").selectAs("title", "heading").where("title", "a").getAsJsonArray();
        t.check(rows.size() == 1 && "a".equals(rows.get(0).getAsJsonObject().get("heading").getAsString()), l("selectAs(column, alias)"));
        rows = db.query().table("ga_notes").selectAs(Note.class, "rank", "position").where("title", "b").getAsJsonArray();
        t.check(rows.size() == 1 && rows.get(0).getAsJsonObject().get("position").getAsInt() == 11, l("selectAs(Class, column, alias)"));
        t.rejects(IllegalStateException.class, () -> new Query(db).selectAs("title", "x"), l("selectAs without a table is refused"));
        t.rejects(IllegalArgumentException.class, () -> db.query(Note.class).selectAs("title", "x; DROP TABLE ga_notes"),
                l("selectAs refuses an unsafe alias"));
    }

    // ------------------------------------------------------------------ parentheses

    private void parentheses() throws Exception {
        Query<?> grouped = db.query().table("ga_notes").where("rank", ">", 0).openParentheses().where("title", "a")
                .orWhere("title", "b").closeParentheses();
        t.equal(grouped.tryCount(), 2L, l("a parenthesized OR group"));
        Query<?> empty = db.query().table("ga_notes").openParentheses().closeParentheses().where("title", "a");
        t.equal(empty.tryCount(), 1L, l("an empty group renders nothing"));
        Query<?> extra = db.query().table("ga_notes").where("title", "a").closeParentheses().closeParentheses();
        t.equal(extra.tryCount(), 1L, l("closing a group that was never opened is ignored"));
        Query<?> unclosed = db.query().table("ga_notes").openParentheses().where("title", "a").orWhere("title", "b");
        t.succeeds(unclosed::tryCount, l("a group left open is closed when the query is rendered"));
        Query<?> nested = db.query().table("ga_notes").openParentheses().openParentheses().where("title", "a").closeParentheses()
                .orWhere("title", "e").closeParentheses().where("rank", ">", 0);
        t.equal(nested.tryCount(), 2L, l("nested groups"));
    }

    // ------------------------------------------------------------------ databases

    private void databases() throws Exception {
        if (!target.equals("sqlite")) {
            String name = "ga_tmp_" + System.nanoTime();
            t.check(db.createDatabase(name), l("createDatabase(name) creates a database"));
            t.check(db.getDatabasesAsJson().toString().contains(name), l("the new database is listed"));
            t.check(!db.createDatabase(name), l("createDatabase returns false when it already exists"));
            t.check(db.dropDatabase(name), l("dropDatabase(name) drops it"));
            t.check(!db.getDatabasesAsJson().toString().contains(name), l("the dropped database is gone"));
            t.check(!db.dropDatabase(name), l("dropDatabase returns false when it does not exist"));
        } else {
            t.check(!db.createDatabase("ignored"), l("SQLite createDatabase returns false (a file is a database)"));
        }
        t.equal(count(), 4L, l("the connection is usable after creating and dropping databases"));
    }

    // ------------------------------------------------------------------ sequences

    private void sequences() throws Exception {
        long next = db.getNextSequecialId("ga_notes", "id");
        long max = db.tryExecuteAsJson("SELECT max(id) AS m FROM ga_notes").get(0).getAsJsonObject().get("m").getAsLong();
        t.check(next > max, l("getNextSequecialId is after the last id"));
        Long reserved = db.getNextSequecialIdAndIncrement("ga_notes", "id");
        Note after = note("z", 9);
        after.tryInsert();
        t.check(reserved != null && after.getId() > reserved, l("getNextSequecialIdAndIncrement reserves the value"));
        db.tryExecuteVoid("DELETE FROM ga_notes");
        t.check(db.getNextSequecialId("ga_notes", "id") > after.getId(), l("an emptied table does not reuse ids"));
    }
}
