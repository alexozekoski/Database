package github.alexozk.database;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.validation.Invalid;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/**
 * Behaviour promised by the README for models, checked on a real database: CRUD and save/refresh semantics,
 * partial updates, foreign and nested models, defaults, unique/not-null validation backed by the database,
 * ModelList batch helpers, cloning, counting and models inside transactions.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class ModelBehaviourTest {

    @Table("mb_teams")
    public static class Team extends ModelSerial<Team> {

        @Column(value = "name", notnull = true, unique = true) public String name;
        @Column(value = "budget", defaultValue = "100") public Integer budget;
    }

    /** Nested model without a table: stored as JSON text in the owner's column. */
    public static class Profile extends Model<Profile> {

        @Column("bio") public String bio;
        @Column("level") public Integer level;
    }

    @Table("mb_users")
    public static class User extends ModelSerial<User> {

        @Column(value = "name", notnull = true) public String name;
        @Column(value = "email", unique = true) public String email;
        @Column("age") public Integer age;
        @Column(value = "team_id", foreignKey = Team.class, foreignInsert = true, foreignOnlyObject = false)
        public Team team;
        @Column("profile") public Profile profile;

        public User() {
        }

        public User(Database database) {
            super(database);
        }
    }

    private final TestKit t;
    private final Database db;
    private final String target;

    private ModelBehaviourTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("ModelBehaviourTest " + target);
        Database db = TestKit.open(args);
        ModelBehaviourTest test = new ModelBehaviourTest(t, db, target);
        try {
            TestKit.quietly(() -> Migration.drop(db, Team.class, User.class));
            Migration.migrate(db, User.class, Team.class); // any order: the referenced table is created first
            test.crud();
            test.partialUpdateAndRefresh();
            test.foreignAndNested();
            test.defaults();
            test.validationAgainstDatabase();
            test.lists();
            test.copies();
            test.transactions();
        } finally {
            // the parent listed first, with rows in both tables: the child must still be dropped first
            t.succeeds(() -> Migration.drop(db, Team.class, User.class), test.l("Migration.drop in any order drops tables with rows"));
            t.check(!db.hasTable("mb_users") && !db.hasTable("mb_teams"), test.l("both tables are gone after the drop"));
            db.tryDisconnect();
        }
        t.done();
    }

    private String l(String text) {
        return target + " " + text;
    }

    private User user(String name, String email, Integer age) {
        User user = new User();
        user.setDatabase(db);
        user.name = name;
        user.email = email;
        user.age = age;
        return user;
    }

    // ------------------------------------------------------------------ CRUD and save

    private void crud() throws Exception {
        User ana = user("Ana", "ana@example.com", 30);
        ana.tryInsert();
        t.check(ana.id != null && ana.created != null && ana.updated != null, l("insert fills id, created, updated"));
        User read = db.query(User.class).where("id", ana.id).tryFirst();
        t.equal(read == null ? null : read.name, "Ana", l("inserted row is read back"));

        User bruno = user("Bruno", "bruno@example.com", 40);
        t.check(bruno.trySave(), l("save() on a new model inserts it"));
        t.check(bruno.id != null, l("save() on a new model assigns an id"));
        long before = db.query(User.class).tryCount();
        bruno.age = 41;
        t.check(bruno.trySave(), l("save() on a stored model succeeds"));
        t.equal(db.query(User.class).tryCount(), before, l("save() on a stored model does not insert a duplicate"));
        t.equal(db.query(User.class).where("id", bruno.id).tryFirst().age, 41, l("save() on a stored model updates"));

        User ghost = user("Ghost", "ghost@example.com", 1);
        ghost.id = 999_999L;
        t.check(!ghost.tryUpdate(), l("update() of a row that does not exist returns false"));

        User carla = user("Carla", "carla@example.com", 25);
        carla.tryInsert();
        t.check(carla.tryDelete(), l("delete() removes a stored row"));
        t.equal(db.query(User.class).where("id", carla.id).tryCount(), 0L, l("deleted row is gone"));
        t.check(!carla.delete(), l("deleting the same row again returns false"));

        t.equal(read.count(), db.query(User.class).tryCount(), l("Model.count() counts the table"));
        t.check(read.checkIfExist("email", "ana@example.com"), l("checkIfExist finds an existing value"));
        t.check(!read.checkIfExist("email", "nobody@example.com"), l("checkIfExist rejects a missing value"));
        t.equal(read.countIfExist("email", "ana@example.com"), 1L, l("countIfExist counts matching rows"));

        try {
            Long next = db.getNextSequecialId(User.class);
            User dani = user("Dani", "dani@example.com", 22);
            dani.tryInsert();
            t.equal(dani.id, next, l("getNextSequecialId predicts the id of the next insert"));
            Long reserved = db.getNextSequecialIdAndIncrement(User.class);
            t.equal(reserved, dani.id + 1, l("getNextSequecialIdAndIncrement returns the next id"));
            User eva = user("Eva", "eva@example.com", 23);
            eva.tryInsert();
            t.check(eva.id != null && eva.id > reserved, l("an id reserved by getNextSequecialIdAndIncrement is not"
                    + " given to the next insert | reserved=" + reserved + " next=" + eva.id));
        } catch (UnsupportedOperationException error) {
            t.check(false, l("getNextSequecialId is implemented | " + error));
        }
    }

    // ------------------------------------------------------------------ partial update and refresh

    private void partialUpdateAndRefresh() throws Exception {
        User elisa = user("Elisa", "elisa@example.com", 50);
        elisa.tryInsert();
        elisa.name = "Changed in memory";
        elisa.age = 51;
        t.check(elisa.tryUpdate("age"), l("update(\"age\") succeeds"));
        User stored = db.query(User.class).where("id", elisa.id).tryFirst();
        t.equal(stored.age, 51, l("update(\"age\") writes age"));
        t.equal(stored.name, "Elisa", l("update(\"age\") leaves the other columns untouched"));

        db.tryExecuteUpdate("UPDATE mb_users SET age = ?, name = ? WHERE id = ?", 77, "Elisa B", elisa.id);
        elisa.tryRefresh();
        t.equal(elisa.age, 77, l("refresh() reloads age"));
        t.equal(elisa.name, "Elisa B", l("refresh() reloads name"));

        db.tryExecuteUpdate("UPDATE mb_users SET age = ?, name = ? WHERE id = ?", 78, "Elisa C", elisa.id);
        elisa.tryRefresh("age");
        t.equal(elisa.age, 78, l("refresh(\"age\") reloads age"));
        t.equal(elisa.name, "Elisa B", l("refresh(\"age\") keeps the other fields"));

        elisa.age = null;
        elisa.tryUpdate();
        t.equal(db.query(User.class).where("id", elisa.id).tryFirst().age, null,
                l("update() writes NULL when a field is cleared"));
    }

    // ------------------------------------------------------------------ foreign and nested models

    private void foreignAndNested() throws Exception {
        User fabio = user("Fabio", "fabio@example.com", 33);
        Team core = new Team();
        core.name = "Core";
        core.budget = 500;
        fabio.team = core;
        Profile profile = new Profile();
        profile.bio = "Likes \"SQL\" and 'quotes'";
        profile.level = 3;
        fabio.profile = profile;
        User orphan = user("Orphan", "orphan@example.com", 1);
        Team detached = new Team();
        detached.name = "Detached";
        orphan.team = detached;
        try {
            orphan.tryInsert();
            t.check(detached.id != null, l("foreignInsert of a model without its own database uses the owner's"
                    + " database (or fails loudly) | team_id stored as "
                    + db.query().table("mb_users").select("team_id").where("id", orphan.id).getAsJsonArray()));
        } catch (Exception error) {
            t.check(true, l("foreignInsert without a database fails loudly"));
        }
        core.setDatabase(db);
        try {
            fabio.tryInsert();
        } catch (Exception error) {
            t.check(false, l("insert with a new foreign model and a nested model | " + error));
            return;
        }
        t.check(core.id != null, l("foreignInsert inserts the referenced model first"));
        User read = db.query(User.class).where("id", fabio.id).tryFirst();
        t.check(read.team != null && core.id.equals(read.team.id), l("foreign model is loaded by id"));
        t.equal(read.team == null ? null : read.team.name, "Core", l("foreign model is filled from its table"));
        t.equal(read.profile == null ? null : read.profile.bio, profile.bio, l("nested model text survives"));
        t.equal(read.profile == null ? null : read.profile.level, 3, l("nested model number survives"));

        JsonObject json = read.toJson();
        t.check(json.has("team_id") && json.get("team_id").isJsonObject(), l("toJson embeds the foreign model"));
        User fromJson = new User();
        fromJson.setDatabase(db);
        fromJson.set(JsonParser.parseString("{\"name\":\"Gil\",\"team_id\":" + core.id + "}").getAsJsonObject());
        t.check(fromJson.team != null && core.id.equals(fromJson.team.id),
                l("set(json) with a foreign id loads the referenced model (foreignOnlyObject = false)"));

        ModelList<User> members = db.query(User.class).where("team_id", core.id).tryGet();
        t.equal(members.size(), 1, l("query by foreign key column"));
    }

    // ------------------------------------------------------------------ defaults

    private void defaults() throws Exception {
        Team docs = new Team();
        docs.setDatabase(db);
        docs.name = "Docs";
        docs.tryInsert();
        docs.tryRefresh();
        t.equal(docs.budget, 100, l("defaultValue is applied when the field is left null on insert"));
    }

    // ------------------------------------------------------------------ validation backed by the database

    private void validationAgainstDatabase() throws Exception {
        User duplicate = user("Dup", "ana@example.com", 20);
        JsonObject errors = duplicate.validate();
        t.check(hasCode(errors, "email", Invalid.CODE_UNIQUE), l("unique email is reported by validate() | " + errors));

        User self = db.query(User.class).where("email", "ana@example.com").tryFirst();
        JsonObject selfErrors = self.validate();
        t.check(selfErrors == null || !selfErrors.has("email"),
                l("unique validation ignores the row itself | " + selfErrors));

        User nameless = user(null, "nameless@example.com", 20);
        t.check(hasCode(nameless.validate(), "name", Invalid.CODE_REQUIRED), l("notnull name is reported"));

        long before = db.query(User.class).tryCount();
        t.check(!duplicate.insert(), l("insert() of a duplicate unique value returns false"));
        t.equal(db.query(User.class).tryCount(), before, l("rejected insert leaves no row"));
        t.rejects(Exception.class, duplicate::tryInsert, l("tryInsert() of a duplicate unique value throws"));
        t.check(db.isConnected() && db.query(User.class).tryCount() == before,
                l("database is still usable after a constraint violation"));
    }

    private static boolean hasCode(JsonObject errors, String column, int code) {
        if (errors == null || !errors.has(column)) {
            return false;
        }
        for (com.google.gson.JsonElement error : errors.getAsJsonArray(column)) {
            if (error.getAsJsonObject().get("code").getAsInt() == code) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ ModelList

    private void lists() throws Exception {
        db.tryExecuteUpdate("DELETE FROM mb_users WHERE name LIKE ?", "List%");
        for (int i = 0; i < 5; i++) {
            user("List" + i, "list" + i + "@example.com", 10 + i).tryInsert();
        }
        ModelList<User> list = db.query(User.class).where("name", "LIKE", "List%").orderByAsc("id").tryGet();
        t.equal(list.size(), 5, l("query returns the 5 list rows"));
        t.equal(list.getIds().length, 5, l("ModelList.getIds"));
        t.equal(Arrays.asList(list.getColumn(String.class, "name")),
                Arrays.asList("List0", "List1", "List2", "List3", "List4"), l("ModelList.getColumn(name)"));
        t.equal(list.getColumnAsList(Integer.class, "age"), Arrays.asList(10, 11, 12, 13, 14),
                l("ModelList.getColumnAsList(age)"));
        t.equal(list.toJson().size(), 5, l("ModelList.toJson"));
        t.equal(list.toJson("name").get(0).getAsJsonObject().keySet(), new HashSet<>(Arrays.asList("name")),
                l("ModelList.toJson(columns) keeps only the requested columns"));

        for (User user : list) {
            user.age += 100;
        }
        list.save();
        List<Integer> ages = db.query(User.class).where("name", "LIKE", "List%").orderByAsc("id").tryGet()
                .getColumnAsList(Integer.class, "age");
        t.equal(ages, Arrays.asList(110, 111, 112, 113, 114), l("ModelList.save persists every element"));

        ModelList<User> again = db.query(User.class).where("name", "LIKE", "List%").orderByAsc("id").tryGet();
        db.tryExecuteUpdate("UPDATE mb_users SET age = ? WHERE name = ?", 1, "List0");
        db.query(User.class).where("name", "LIKE", "List%").orderByAsc("id").tryGet(again);
        t.equal(again.get(0).age, 1, l("tryGet(existingList) refreshes the models already in the list"));

        list.delete();
        t.equal(db.query(User.class).where("name", "LIKE", "List%").tryCount(), 0L,
                l("ModelList.delete removes every element"));
    }

    // ------------------------------------------------------------------ clone, copy and partial set

    private void copies() throws Exception {
        User original = db.query(User.class).where("email", "ana@example.com").tryFirst();
        User clone = original.clone();
        t.check(clone != original, l("clone() returns a new instance"));
        t.equal(clone.email, original.email, l("clone() copies the fields"));
        clone.name = "Clone";
        t.equal(original.name, "Ana", l("changing the clone does not change the original"));

        User target = new User();
        target.copy(original);
        t.equal(target.email, original.email, l("copy() copies the fields"));

        User partial = user("Keep", "keep@example.com", 9);
        partial.set(JsonParser.parseString("{\"name\":\"New\",\"age\":10}").getAsJsonObject(), "age");
        t.equal(partial.name, "Keep", l("set(json, \"age\") does not touch name"));
        t.equal(partial.age, 10, l("set(json, \"age\") sets age"));
    }

    // ------------------------------------------------------------------ models inside transactions

    private void transactions() throws Exception {
        long before = db.query(User.class).tryCount();
        try {
            db.executeTransaction(tx -> {
                User inside = new User(tx);
                inside.name = "Rolled back";
                inside.email = "rollback@example.com";
                inside.tryInsert();
                User other = db.query(User.class).where("email", "ana@example.com").tryFirst();
                other.age = 99;
                other.tryUpdate();
                throw new IllegalStateException("abort");
            });
        } catch (IllegalStateException expected) {
            // rollback requested by the block
        }
        t.equal(db.query(User.class).tryCount(), before, l("model insert inside a failed transaction is rolled back"));
        t.equal(db.query(User.class).where("email", "ana@example.com").tryFirst().age, 30,
                l("model update inside a failed transaction is rolled back"));

        db.executeTransaction(tx -> {
            User inside = new User(tx);
            inside.name = "Committed";
            inside.email = "commit@example.com";
            inside.tryInsert();
            tx.executeTransaction(nested -> nested.tryExecuteUpdate(
                    "UPDATE mb_users SET age = ? WHERE email = ?", 5, "commit@example.com"));
        });
        User committed = db.query(User.class).where("email", "commit@example.com").tryFirst();
        t.check(committed != null && Integer.valueOf(5).equals(committed.age),
                l("model insert and nested transaction commit together"));
    }
}
