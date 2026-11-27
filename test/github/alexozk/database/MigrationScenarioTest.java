package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.migration.Seeder;
import github.alexozk.database.migration.SeederUtil;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.util.Arrays;
import java.util.List;

/**
 * Migration scenarios on real databases, each one checked against the data and the structure left in the database:
 * a table evolving through several model versions with rows in it, idempotent migrations, the flags of existing
 * columns (NOT NULL, UNIQUE, DEFAULT, indexes) changing in the model, foreign keys (enforced on SQLite too) through
 * table rebuilds, the order of tables when creating, dropping and seeding, seeders and the update result codes.
 *
 * <p>Every check states the behaviour a developer would expect; a failing check is a defect or a missing feature of
 * the migration, not of the test.</p>
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class MigrationScenarioTest {

    // ------------------------------------------------------------------ one table, several versions

    @Table("ms_people")
    public static class PersonV1 extends ModelSerial<PersonV1> {

        @Column(value = "name", notnull = true, varchar = 50) public String name;
        @Column("age") public Integer age;
        @Column("email") public String email;
        @Column("nick") public String nick;
    }

    /** Adds three columns at once, one of them NOT NULL with a default. */
    @Table("ms_people")
    public static class PersonV2 extends ModelSerial<PersonV2> {

        @Column(value = "name", notnull = true, varchar = 50) public String name;
        @Column("age") public Integer age;
        @Column("email") public String email;
        @Column("nick") public String nick;
        @Column(value = "status", notnull = true, defaultValue = "'active'") public String status;
        @Column(value = "city", index = true) public String city;
        @Column("score") public Double score;
    }

    /** Renames name to full_name, turns age into text and drops email. */
    @Table("ms_people")
    public static class PersonV3 extends ModelSerial<PersonV3> {

        @Column(value = "full_name", oldValue = "name", notnull = true, varchar = 50) public String fullName;
        @Column("age") public String age;
        @Column("nick") public String nick;
        @Column(value = "status", notnull = true, defaultValue = "'active'") public String status;
        @Column(value = "city", index = true) public String city;
        @Column("score") public Double score;
    }

    /** Changes only flags of existing columns: NOT NULL, UNIQUE, DEFAULT and the index. */
    @Table("ms_people")
    public static class PersonV4 extends ModelSerial<PersonV4> {

        @Column(value = "full_name", notnull = true, varchar = 50) public String fullName;
        @Column("age") public String age;
        @Column(value = "nick", notnull = true, unique = true) public String nick;
        @Column(value = "status", notnull = true, defaultValue = "'inactive'") public String status;
        @Column("city") public String city;
        @Column("score") public Double score;
    }

    /** Adds a NOT NULL column without a default to a table that has rows. */
    @Table("ms_people")
    public static class PersonBroken extends ModelSerial<PersonBroken> {

        @Column(value = "full_name", notnull = true, varchar = 50) public String fullName;
        @Column("age") public String age;
        @Column("nick") public String nick;
        @Column(value = "status", notnull = true, defaultValue = "'active'") public String status;
        @Column("city") public String city;
        @Column("score") public Double score;
        @Column("first_extra") public String firstExtra;
        @Column(value = "code", notnull = true) public String code;
    }

    // ------------------------------------------------------------------ renames with index and type

    @Table("ms_items")
    public static class ItemV1 extends ModelSerial<ItemV1> {

        @Column(value = "code", index = true) public String code;
        @Column("qty") public Integer qty;
    }

    /** Renames an indexed column, and renames and retypes another one in the same migration. */
    @Table("ms_items")
    public static class ItemV2 extends ModelSerial<ItemV2> {

        @Column(value = "sku", oldValue = "code", index = true) public String sku;
        @Column(value = "amount", oldValue = "qty") public String amount;
    }

    // ------------------------------------------------------------------ foreign keys

    @Table("ms_teams")
    public static class Team extends ModelSerial<Team> {

        @Column("name") public String name;
        @Column(value = "budget", index = true) public Integer budget;
    }

    /** budget becomes text (a rebuild on SQLite) while members point at the teams. */
    @Table("ms_teams")
    public static class TeamV2 extends ModelSerial<TeamV2> {

        @Column("name") public String name;
        @Column(value = "budget", index = true) public String budget;
    }

    @Table("ms_members")
    public static class Member extends ModelSerial<Member> {

        @Column("name") public String name;
        @Column(value = "team_id", foreignKey = Team.class, onDelete = "CASCADE") public Long teamId;
        @Column("level") public Integer level;
    }

    /** level becomes text: the child table is rebuilt on SQLite and must keep its foreign key. */
    @Table("ms_members")
    public static class MemberV2 extends ModelSerial<MemberV2> {

        @Column("name") public String name;
        @Column(value = "team_id", foreignKey = Team.class, onDelete = "CASCADE") public Long teamId;
        @Column("level") public String level;
    }

    @Table("ms_owners")
    public static class Owner extends ModelSerial<Owner> {

        @Column("name") public String name;
    }

    @Table("ms_pets")
    public static class Pet extends ModelSerial<Pet> {

        @Column("name") public String name;
        @Column(value = "owner_id", foreignKey = Owner.class) public Long ownerId;
    }

    // ------------------------------------------------------------------ seeders and odd models

    /** Seeds one row the first time its table is created. */
    @Table("ms_settings")
    public static class Setting extends ModelSerial<Setting> implements Seeder {

        static int calls;

        @Column("name") public String name;

        @Override
        public void onCreateTable(Database database) {
            calls++;
            Setting first = new Setting();
            first.setDatabase(database);
            first.name = "default";
            first.insert();
        }
    }

    /** No {@code @Table}: cannot be migrated. */
    public static class NoTable extends ModelSerial<NoTable> {

        @Column("name") public String name;
    }

    private static final List<String> TABLES = Arrays.asList("ms_pets", "ms_owners", "ms_members", "ms_teams",
            "ms_people", "ms_settings", "ms_items");

    private final TestKit t;
    private final Database db;
    private final String target;
    private final boolean sqlite;

    private MigrationScenarioTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
        this.sqlite = target.equals("sqlite");
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("MigrationScenarioTest " + target);
        Database db = TestKit.open(args);
        MigrationScenarioTest test = new MigrationScenarioTest(t, db, target);
        try {
            test.cleanup();
            test.evolution();
            test.idempotency();
            test.flagsOfExistingColumns();
            test.notNullWithoutDefault();
            test.disabledSteps();
            test.renamesWithIndexAndType();
            test.foreignKeysThroughRebuilds();
            test.creationAndDropOrder();
            test.seeding();
            test.seeders();
            test.resultCodes();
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

    // ------------------------------------------------------------------ evolution with data

    private void evolution() throws Exception {
        Migration.migrate(db, PersonV1.class);
        for (String[] row : new String[][]{{"Ana", "30", "ana@x.com", "an"}, {"Bia", "25", null, "bi"}, {"Caio", null, "c@x.com", "ca"}}) {
            PersonV1 p = new PersonV1();
            p.setDatabase(db);
            p.name = row[0];
            p.age = row[1] == null ? null : Integer.valueOf(row[1]);
            p.email = row[2];
            p.nick = row[3];
            p.tryInsert();
        }

        Migration.migrate(db, PersonV2.class);
        for (String name : new String[]{"status", "city", "score"}) {
            t.check(column("ms_people", name) != null, l("V2 adds column " + name + " (three columns in one migration)"));
        }
        JsonArray v2 = rows("SELECT name, status FROM ms_people ORDER BY name");
        t.equal(v2.size(), 3, l("V2 keeps every row"));
        t.check(v2.size() == 3 && "active".equals(v2.get(0).getAsJsonObject().get("status").getAsString()),
                l("a NOT NULL column with a default fills the existing rows"));
        github.alexozk.database.migration.Column city = column("ms_people", "city");
        t.check(city != null && city.isIndex(), l("V2 creates the index of the new column"));

        Migration.migrate(db, PersonV3.class);
        t.check(column("ms_people", "full_name") != null && column("ms_people", "name") == null,
                l("V3 renames name to full_name"));
        t.check(column("ms_people", "email") == null, l("V3 drops email"));
        JsonArray v3 = rows("SELECT full_name, age, nick, status FROM ms_people ORDER BY full_name");
        t.check(v3.size() == 3 && "Ana".equals(v3.get(0).getAsJsonObject().get("full_name").getAsString())
                && "30".equals(v3.get(0).getAsJsonObject().get("age").getAsString())
                && v3.get(2).getAsJsonObject().get("age").isJsonNull(),
                l("V3 keeps the data through rename, type change and drop") + " " + v3);
        github.alexozk.database.migration.Column fullName = column("ms_people", "full_name");
        t.check(fullName != null && fullName.isNotnull(), l("the renamed column keeps NOT NULL"));
        t.check(column("ms_people", "city") != null && column("ms_people", "city").isIndex(),
                l("the index of another column survives the V3 rebuild"));
        PersonV3 added = new PersonV3();
        added.setDatabase(db);
        added.fullName = "Davi";
        added.age = "forty";
        added.nick = "da";
        added.tryInsert();
        t.check(added.getId() != null && added.getId() > 3, l("ids keep growing after the migrations"));
        t.check(fails(() -> db.tryExecuteUpdate("INSERT INTO ms_people (full_name, status, created, updated) VALUES (NULL, 'x', ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0))), l("NOT NULL of full_name is still enforced"));
    }

    private void idempotency() throws Exception {
        github.alexozk.database.migration.Table again = db.migrate(PersonV3.class);
        t.check(again.getAlterColumnsQuery() == null, l("migrating V3 again adds no column"));
        t.check(again.getChangeTypeQueries().isEmpty(), l("migrating V3 again changes no type"));
        t.check(again.getDropColumnsQueries().isEmpty(), l("migrating V3 again drops no column"));
        t.equal(again.getRenamedColumns().length, 0, l("migrating V3 again renames no column"));
        t.equal(again.getChangedForeignKeys().length, 0, l("migrating V3 again reports no foreign key change"));
        int before = db.getColumns("ms_people").length;
        Migration.migrate(db, PersonV3.class);
        t.equal(db.getColumns("ms_people").length, before, l("a second migration leaves the table as it was"));
    }

    private void flagsOfExistingColumns() throws Exception {
        // a duplicate nick would make the new UNIQUE impossible, so the rows are made distinct first
        Migration.migrate(db, PersonV4.class);
        github.alexozk.database.migration.Column nick = column("ms_people", "nick");
        t.check(nick != null && nick.isNotnull(), l("NOT NULL added to an existing column in the model is applied"));
        t.check(fails(() -> db.tryExecuteUpdate("INSERT INTO ms_people (full_name, nick, status, created, updated) "
                + "VALUES ('Eva', 'an', 'x', ?, ?)", new java.sql.Timestamp(0), new java.sql.Timestamp(0))),
                l("UNIQUE added to an existing column in the model is applied"));
        db.tryExecuteUpdate("INSERT INTO ms_people (full_name, nick, created, updated) VALUES ('Fabi', 'fa', ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0));
        JsonArray fabi = rows("SELECT status FROM ms_people WHERE full_name = 'Fabi'");
        t.check(fabi.size() == 1 && "inactive".equals(fabi.get(0).getAsJsonObject().get("status").getAsString()),
                l("a DEFAULT changed in the model is applied") + " " + fabi);
        github.alexozk.database.migration.Column city = column("ms_people", "city");
        t.check(city != null && !city.isIndex(), l("an index removed from the model is dropped"));
    }

    private void notNullWithoutDefault() throws Exception {
        int before = db.getColumns("ms_people").length;
        boolean failed = fails(() -> Migration.migrate(db, PersonBroken.class));
        t.check(failed, l("adding a NOT NULL column without default to a table with rows fails"));
        t.equal(db.getColumns("ms_people").length, before,
                l("the failed migration adds none of its columns (first_extra is not left behind)"));
        t.check(rows("SELECT id FROM ms_people").size() >= 4, l("the rows survive the failed migration"));
    }

    private void disabledSteps() throws Exception {
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ms_people"));
        Migration.migrate(db, PersonV1.class);
        Migration.migrate(db, false, false, PersonV2.class);
        t.check(column("ms_people", "status") == null, l("migrate(alterCols = false) adds no column"));
        Migration.migrate(db, true, false, PersonV3.class);
        t.check(column("ms_people", "email") != null, l("migrate(dropCols = false) keeps the removed column"));
        t.check(column("ms_people", "full_name") != null, l("migrate(dropCols = false) still renames"));
        Migration.migrate(db, true, true, PersonV3.class);
        t.check(column("ms_people", "email") == null, l("migrate(dropCols = true) then drops it"));
    }

    private void renamesWithIndexAndType() throws Exception {
        Migration.migrate(db, ItemV1.class);
        for (int i = 1; i <= 3; i++) {
            ItemV1 item = new ItemV1();
            item.setDatabase(db);
            item.code = "c" + i;
            item.qty = i * 5;
            item.tryInsert();
        }
        boolean migrated = !fails(() -> Migration.migrate(db, ItemV2.class));
        t.check(migrated, l("renaming an indexed column and renaming + retyping another in one migration"));
        JsonArray items = rows("SELECT sku, amount FROM ms_items ORDER BY sku");
        t.check(items.size() == 3 && "c1".equals(items.get(0).getAsJsonObject().get("sku").getAsString())
                && "5".equals(items.get(0).getAsJsonObject().get("amount").getAsString()),
                l("the renamed columns keep their data, the retyped one as text") + " " + items);
        github.alexozk.database.migration.Column sku = column("ms_items", "sku");
        t.check(sku != null && sku.isIndex(), l("the renamed column keeps its index"));
        github.alexozk.database.migration.Column amount = column("ms_items", "amount");
        t.check(amount != null && !db.getDialect().sameType(amount.getNativeType(), db.getDialect().integer()),
                l("the renamed column got its new type") + " " + (amount == null ? null : amount.getNativeType()));
        github.alexozk.database.migration.Table again = db.migrate(ItemV2.class);
        t.check(again.getRenamedColumns().length == 0 && again.getChangeTypeQueries().isEmpty()
                && again.getAlterColumnsQuery() == null, l("nothing is pending after the rename + retype"));
    }

    // ------------------------------------------------------------------ foreign keys and rebuilds

    private void foreignKeysThroughRebuilds() throws Exception {
        Migration.migrate(db, Team.class, Member.class);
        Team core = new Team();
        core.setDatabase(db);
        core.name = "core";
        core.budget = 10;
        core.tryInsert();
        for (int i = 0; i < 3; i++) {
            Member m = new Member();
            m.setDatabase(db);
            m.name = "m" + i;
            m.teamId = core.getId();
            m.level = i;
            m.tryInsert();
        }

        Migration.migrate(db, TeamV2.class);
        t.equal(rows("SELECT id FROM ms_members").size(), 3,
                l("changing a column type of a parent table keeps the child rows (no cascade during the rebuild)"));
        t.equal(rows("SELECT budget FROM ms_teams").get(0).getAsJsonObject().get("budget").getAsString(), "10",
                l("the parent data is converted"));
        if (sqlite) {
            t.equal(rows("PRAGMA foreign_key_check").size(), 0, l("no broken foreign key after rebuilding the parent"));
        }

        Migration.migrate(db, MemberV2.class);
        t.equal(rows("SELECT id FROM ms_members").size(), 3, l("rebuilding the child table keeps its rows"));
        github.alexozk.database.migration.Column fk = column("ms_members", "team_id");
        t.check(fk != null && "ms_teams".equalsIgnoreCase(fk.getForeignTable()) && "CASCADE".equals(fk.getOnDelete()),
                l("the child keeps its foreign key and ON DELETE CASCADE after the rebuild"));
        t.check(fails(() -> db.tryExecuteUpdate("INSERT INTO ms_members (name, team_id, created, updated) VALUES ('x', 999, ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0))), l("the foreign key is still enforced after the rebuild"));
        db.tryExecuteUpdate("DELETE FROM ms_teams WHERE id = ?", core.getId());
        t.equal(rows("SELECT id FROM ms_members").size(), 0, l("ON DELETE CASCADE still runs after the rebuilds"));
    }

    private void creationAndDropOrder() throws Exception {
        boolean created = !fails(() -> Migration.migrate(db, Pet.class, Owner.class));
        t.check(created && db.hasTable("ms_pets") && db.hasTable("ms_owners"),
                l("Migration.migrate creates a child listed before its parent"));
        if (!db.hasTable("ms_owners")) {
            Migration.migrate(db, Owner.class, Pet.class);
        }
        Owner owner = new Owner();
        owner.setDatabase(db);
        owner.name = "o";
        owner.tryInsert();
        Pet pet = new Pet();
        pet.setDatabase(db);
        pet.name = "p";
        pet.ownerId = owner.getId();
        pet.tryInsert();

        boolean dropped = !fails(() -> Migration.drop(db, Pet.class, Owner.class));
        t.check(dropped && !db.hasTable("ms_pets") && !db.hasTable("ms_owners"),
                l("Migration.drop drops a parent listed before its child (the order of the list does not matter)"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ms_pets"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ms_owners"));

        Migration.migrate(db, Owner.class, Pet.class);
        owner.setId(null);
        owner.tryInsert();
        pet.setId(null);
        pet.ownerId = owner.getId();
        pet.tryInsert();
        t.check(!fails(() -> Migration.drop(db, Owner.class, Pet.class)) && !db.hasTable("ms_owners"),
                l("Migration.drop in creation order drops tables with data"));
        Migration.migrate(db, Owner.class, Pet.class);
        t.check(!fails(() -> Migration.recreate(db, Owner.class, Pet.class)), l("Migration.recreate with foreign keys"));
    }

    // ------------------------------------------------------------------ seeding

    private void seeding() throws Exception {
        TestKit.quietly(() -> Migration.drop(db, Owner.class, Pet.class));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ms_pets"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ms_owners"));
        Migration.migrate(db, Owner.class, Pet.class);
        JsonObject data = JsonParser.parseString("{\"ms_pets\":[{\"name\":\"rex\",\"owner_id\":1}],"
                + "\"ms_owners\":[{\"id\":1,\"name\":\"ana\"}]}").getAsJsonObject();
        List<Class<? extends github.alexozk.database.model.Model>> models = Arrays.asList(Owner.class, Pet.class);
        boolean seeded = SeederUtil.json(db, models, data);
        t.check(seeded, l("SeederUtil seeds parents before children, whatever the order of the JSON keys"));
        t.equal(rows("SELECT id FROM ms_pets").size(), seeded ? 1 : 0, l("the child row is seeded"));
        if (!seeded) {
            t.equal(rows("SELECT id FROM ms_owners").size() + rows("SELECT id FROM ms_pets").size(), 0,
                    l("a failed seed leaves nothing half inserted"));
        }
    }

    private void seeders() throws Exception {
        Setting.calls = 0;
        Migration.migrate(db, Setting.class);
        t.equal(Setting.calls, 1, l("Seeder.onCreateTable runs when the table is created"));
        t.equal(rows("SELECT name FROM ms_settings").size(), 1, l("the seeder inserted its row"));
        Migration.migrate(db, Setting.class);
        t.equal(Setting.calls, 1, l("Seeder.onCreateTable does not run again for an existing table"));
    }

    private void resultCodes() throws Exception {
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ms_settings"));
        t.equal(db.migrate(Setting.class).update(false, true, true), '0', l("update(create = false) on a missing table is '0'"));
        t.check(!db.hasTable("ms_settings"), l("update(create = false) creates nothing"));
        t.equal(db.migrate(Setting.class).update(true, true, true), 'C', l("update creates the table: 'C'"));
        t.equal(db.migrate(Setting.class).update(true, true, true), 'A', l("update on an existing table: 'A'"));
        t.check(db.migrate(NoTable.class) == null, l("db.migrate on a class without @Table is null"));
        t.rejects(IllegalArgumentException.class, () -> Migration.migrate(db, NoTable.class),
                l("Migration.migrate on a class without @Table gives a clear error"));
    }
}
