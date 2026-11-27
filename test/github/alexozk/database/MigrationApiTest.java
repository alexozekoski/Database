package github.alexozk.database;

import github.alexozk.database.dialect.Dialect;
import github.alexozk.database.dialect.MySQLDialect;
import github.alexozk.database.migration.Column;
import github.alexozk.database.migration.Table;
import java.sql.Types;
import java.util.Arrays;

/**
 * The hand-written migration API ({@link Table} and {@link Column} builders): the CREATE TABLE text for each
 * dialect, foreign keys with ON DELETE/ON UPDATE actions that really cascade, indexes, column flags, and the MySQL
 * DDL (ADD/DROP/RENAME COLUMN, types read from JDBC metadata), which is checked as text because no MySQL server
 * runs here.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class MigrationApiTest {

    @github.alexozk.database.model.Table("ma_fk_teams")
    public static class FkTeam extends github.alexozk.database.model.ModelSerial<FkTeam> {

        @github.alexozk.database.model.Column("name") public String name;
    }

    /** The table as created. */
    @github.alexozk.database.model.Table("ma_fk_members")
    public static class FkMember extends github.alexozk.database.model.ModelSerial<FkMember> {

        @github.alexozk.database.model.Column(value = "team_id", foreignKey = FkTeam.class, onDelete = "CASCADE")
        public Long teamId;
        @github.alexozk.database.model.Column("plain_id") public Long plainId;
    }

    /** Same keys written differently: no change. */
    @github.alexozk.database.model.Table("ma_fk_members")
    public static class FkMemberSame extends github.alexozk.database.model.ModelSerial<FkMemberSame> {

        @github.alexozk.database.model.Column(value = "team_id", foreign = "MA_FK_TEAMS", key = "id", onDelete = "cascade")
        public Long teamId;
        @github.alexozk.database.model.Column("plain_id") public Long plainId;
    }

    /** Another ON DELETE action, a key removed and a key added. */
    @github.alexozk.database.model.Table("ma_fk_members")
    public static class FkMemberChanged extends github.alexozk.database.model.ModelSerial<FkMemberChanged> {

        @github.alexozk.database.model.Column(value = "team_id", foreignKey = FkTeam.class, onDelete = "SET NULL")
        public Long teamId;
        @github.alexozk.database.model.Column(value = "plain_id", foreignKey = FkTeam.class) public Long plainId;
    }

    /** No foreign keys at all. */
    @github.alexozk.database.model.Table("ma_fk_members")
    public static class FkMemberNone extends github.alexozk.database.model.ModelSerial<FkMemberNone> {

        @github.alexozk.database.model.Column("team_id") public Long teamId;
        @github.alexozk.database.model.Column("plain_id") public Long plainId;
    }

    private final TestKit t;
    private final Database db;
    private final String target;

    private MigrationApiTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("MigrationApiTest " + target);
        Database db = TestKit.open(args);
        MigrationApiTest test = new MigrationApiTest(t, db, target);
        try {
            test.cleanup();
            test.handWrittenTables();
            test.columnFlags();
            test.foreignKeysReadBack();
            test.mysqlText();
        } finally {
            test.cleanup();
            db.tryDisconnect();
        }
        t.done();
    }

    private void cleanup() {
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ma_members"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ma_teams"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ma_fk_members"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS ma_fk_teams"));
    }

    private String l(String text) {
        return target + " " + text;
    }

    /** Builds the same two tables on any database (a MySQL instance that never connects is enough for the text). */
    private static Table[] build(Database database) throws Exception {
        Table teams = new Table("ma_teams", database);
        teams.serialModel();
        teams.string("name", 80).notnull().unique();
        Table members = new Table("ma_members", database);
        members.serialModel();
        members.string("nick", 40).notnull().index();
        members.integer("age").defaultValue("18");
        members.bigint("points");
        members.numeric("score", 8, 2);
        members.decimal("rate", 5, 3);
        members.time("starts_at");
        members.date("born");
        members.character("grade", 1);
        members.booleano("active");
        members.text("bio");
        members.bigint("team_id").foreignKey("ma_teams", "id").onDelete("CASCADE").onUpdate("CASCADE");
        return new Table[]{teams, members};
    }

    // ------------------------------------------------------------------ hand-written tables

    private void handWrittenTables() throws Exception {
        // SQLite connections enforce foreign keys by default, so the cascade check runs on the shared connection
        handWrittenTables(db);
    }

    private void handWrittenTables(Database db) throws Exception {
        Table[] tables = build(db);
        Table teams = tables[0];
        Table members = tables[1];
        String create = members.getCreateQuery();
        String q = db.getDialect().carrot();
        t.check(create.startsWith("CREATE TABLE " + q + "ma_members" + q), l("getCreateQuery starts with the quoted table"));
        t.check(create.contains("REFERENCES " + q + "ma_teams" + q) && create.toUpperCase().contains("ON DELETE CASCADE")
                && create.toUpperCase().contains("ON UPDATE CASCADE"), l("foreign key with ON DELETE/ON UPDATE actions"));
        t.equal(members.getIndexQuery("ma_members_nick_idx"), db.getDialect().createIndex("ma_members_nick_idx",
                "ma_members", "nick"), l("getIndexQuery lists the indexed columns"));
        t.check(teams.getIndexQuery("none") == null, l("getIndexQuery is null without indexed columns"));
        t.equal(members.getColumns().length, 14, l("getColumns lists every column"));
        t.check(members.getDatabase() == db, l("getDatabase"));

        t.check(teams.create(), l("create() the parent table"));
        t.check(members.create(), l("create() the table with a foreign key"));
        t.check(teams.exists() && members.exists(), l("exists() after create()"));
        t.check(db.hasTable("ma_members"), l("the table is in the database"));
        db.tryExecuteUpdate("INSERT INTO ma_teams (id, name, created, updated) VALUES (1, 'core', ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0));
        db.tryExecuteUpdate("INSERT INTO ma_members (nick, team_id, created, updated) VALUES ('ana', 1, ?, ?)",
                new java.sql.Timestamp(0), new java.sql.Timestamp(0));
        t.equal(db.tryExecuteAsJson("SELECT age FROM ma_members").get(0).getAsJsonObject().get("age").getAsInt(), 18,
                l("defaultValue is applied by the database"));
        db.tryExecuteUpdate("UPDATE ma_teams SET id = 2 WHERE id = 1");
        t.equal(db.tryExecuteAsJson("SELECT team_id FROM ma_members").get(0).getAsJsonObject().get("team_id").getAsLong(),
                2L, l("ON UPDATE CASCADE updates the members"));
        db.tryExecuteUpdate("DELETE FROM ma_teams WHERE id = 2");
        t.equal(db.tryExecuteAsJson("SELECT count(*) AS n FROM ma_members").get(0).getAsJsonObject().get("n").getAsInt(), 0,
                l("ON DELETE CASCADE removes the members"));

        Table reopened = new Table("ma_members", db);
        t.check(reopened.exists(), l("a Table opened on an existing table knows it exists"));
        t.equal(reopened.getColumns().length, 14, l("a reopened Table reads its columns from the database"));
        Column nick = column(reopened, "nick");
        Column age = column(reopened, "age");
        t.check(nick != null && nick.isNotnull(), l("a NOT NULL column is read back as NOT NULL"));
        t.check(age != null && !age.isNotnull(), l("a nullable column is read back as nullable"));
        Column team = column(reopened, "team_id");
        t.check(team != null && "ma_teams".equalsIgnoreCase(team.getForeignTable()) && "id".equalsIgnoreCase(team.getForeignColumn()),
                l("getColumns reads the referenced table and column"));
        t.check(team != null && "CASCADE".equals(team.getOnDelete()) && "CASCADE".equals(team.getOnUpdate()),
                l("getColumns reads ON DELETE and ON UPDATE"));
        t.check(nick != null && nick.getForeignTable() == null && nick.getOnDelete() == null,
                l("a column without a foreign key has none"));
        com.google.gson.JsonObject keys = db.foreingKeys("ma_members");
        com.google.gson.JsonObject key = keys.has("team_id") ? keys.getAsJsonObject("team_id") : new com.google.gson.JsonObject();
        t.check(key.has("foreign_table") && "ma_teams".equalsIgnoreCase(key.get("foreign_table").getAsString())
                && "id".equalsIgnoreCase(key.get("foreign_column").getAsString())
                && "ma_members".equalsIgnoreCase(key.get("table").getAsString()),
                l("foreingKeys names the referenced table and column") + " " + keys);
        t.check(members.dropTable() && !members.exists() && !db.hasTable("ma_members"), l("dropTable()"));
        t.check(teams.dropTable() && !db.hasTable("ma_teams"), l("dropTable() on the parent table"));
    }

    private static Column column(Table table, String name) {
        return Arrays.stream(table.getColumns()).filter(c -> c.getName().equalsIgnoreCase(name)).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ foreign keys and migrations

    private void foreignKeysReadBack() throws Exception {
        github.alexozk.database.migration.Migration.migrate(db, FkTeam.class, FkMember.class);
        Table created = new Table("ma_fk_members", db);
        Column team = column(created, "team_id");
        t.check(team != null && "ma_fk_teams".equalsIgnoreCase(team.getForeignTable()) && "CASCADE".equals(team.getOnDelete())
                && team.getOnUpdate() == null, l("a model foreign key is read back with its ON DELETE action"));
        t.equal(db.migrate(FkMember.class).getChangedForeignKeys().length, 0, l("no foreign key change for the same model"));
        t.equal(db.migrate(FkMemberSame.class).getChangedForeignKeys().length, 0,
                l("foreign/key and lower-case actions describe the same key"));
        Column[] changed = db.migrate(FkMemberChanged.class).getChangedForeignKeys();
        t.equal(Arrays.stream(changed).map(Column::getName).sorted().toArray(), new String[]{"plain_id", "team_id"},
                l("a different ON DELETE action and a new key are reported"));
        Column target = Arrays.stream(changed).filter(c -> c.getName().equals("team_id")).findFirst().get().getTarget();
        t.equal(target.getOnDelete(), "SET NULL", l("the reported column carries the model definition"));
        t.equal(Arrays.stream(db.migrate(FkMemberNone.class).getChangedForeignKeys()).map(Column::getName).toArray(),
                new String[]{"team_id"}, l("a key removed from the model is reported"));
        github.alexozk.database.migration.Migration.migrate(db, FkMemberChanged.class);
        Column after = column(new Table("ma_fk_members", db), "team_id");
        t.check(after != null && "CASCADE".equals(after.getOnDelete()),
                l("migrating a model with changed foreign keys does not alter the existing key"));
        t.equal(db.migrate(FkMemberChanged.class).getChangedForeignKeys().length, 2,
                l("foreign key changes stay reported after the migration (they are not applied automatically)"));
    }

    // ------------------------------------------------------------------ column flags

    private void columnFlags() {
        Dialect d = db.getDialect();
        Column column = new Column("code", d.varchar(10), d, false);
        t.check(!column.isUnique() && !column.isIndex() && !column.isNotnull(), l("a new column has no flags"));
        t.check(column.isModified(), l("a new column counts as modified until it is created"));
        t.check(column.nullable(false).isNotnull() && !column.nullable(true).isNotnull() && !column.nullable().isNotnull(),
                l("nullable(false) means NOT NULL, nullable() accepts NULL"));
        column.unique().index();
        t.check(column.isUnique() && column.isIndex(), l("unique() and index()"));
        column.unique(false).index(false);
        t.check(!column.isUnique() && !column.isIndex(), l("unique(false) and index(false)"));
        column.foreignKey("ma_teams", "id").onDelete("SET NULL").onUpdate("RESTRICT");
        t.check("SET NULL".equals(column.getOnDelete()) && "RESTRICT".equals(column.getOnUpdate()),
                l("onDelete and onUpdate are kept"));
        column.setOnUpdate("NO ACTION");
        t.equal(column.getOnUpdate(), "NO ACTION", l("setOnUpdate"));
        column.setType(d.text());
        t.equal(column.getType(), d.text(), l("setType"));
        t.check(column.toString().contains(d.text()), l("toString uses the new type"));
    }

    // ------------------------------------------------------------------ MySQL text

    private void mysqlText() throws Exception {
        MySQL mysql = new MySQL() {
            @Override
            public boolean hasTable(String table) {
                return false; // never connected: the tables are built from scratch
            }
        };
        Dialect my = mysql.getDialect();
        t.check(my instanceof MySQLDialect, l("MySQL uses MySQLDialect"));
        Table[] tables = build(mysql);
        String create = tables[1].getCreateQuery();
        t.check(create.startsWith("CREATE TABLE `ma_members`"), l("MySQL CREATE TABLE uses backticks"));
        t.check(create.contains("AUTO_INCREMENT"), l("MySQL serial id uses AUTO_INCREMENT"));
        t.check(create.contains("`nick` VARCHAR(40)") && create.contains("NOT NULL"), l("MySQL VARCHAR and NOT NULL"));
        t.check(create.contains("REFERENCES `ma_teams`(`id`)") || create.contains("REFERENCES `ma_teams` (`id`)"),
                l("MySQL foreign key reference") + " " + create.replace('\n', ' '));
        t.check(create.contains("BLOB") || !create.contains("BYTEA"), l("MySQL never uses BYTEA"));
        t.equal(my.blob(), "BLOB", l("MySQL blob type"));
        t.equal(my.smallint(), "SMALLINT", l("MySQL smallint type"));
        t.equal(my.createTable("a`b"), "CREATE TABLE `a``b`", l("MySQL createTable escapes backticks"));
        t.equal(my.createDatabase("app"), "CREATE DATABASE `app`", l("MySQL createDatabase"));
        t.equal(my.createIndex("i", "t", "a", "b"), "CREATE INDEX `i` ON `t`(`a`, `b`)", l("MySQL createIndex"));
        t.equal(my.dropIndex("i", "t"), "DROP INDEX `i` ON `t`", l("MySQL dropIndex names the table"));

        Table members = tables[1];
        Column nick = new Column("nickname", my.varchar(20), my, false);
        Column bio = new Column("about", my.text(), my, false);
        t.equal(my.addColumn(members, new Column[]{nick, bio}),
                "ALTER TABLE `ma_members`\nADD COLUMN " + nick + ",\nADD COLUMN " + bio + ";", l("MySQL addColumn adds several columns"));
        t.equal(my.dropColumn(members, new Column[]{nick, bio}),
                "ALTER TABLE `ma_members`\nDROP COLUMN `nickname`,\nDROP COLUMN `about`;", l("MySQL dropColumn drops several columns"));
        Column renamed = new Column("nick_name", my.varchar(20), my, true);
        renamed.setOldValue("nick");
        t.equal(my.renameColumn(members, renamed), "ALTER TABLE `ma_members` RENAME COLUMN `nick` TO `nick_name`;",
                l("MySQL renameColumn"));

        t.equal(my.castTypeSQL("n", null, "VARCHAR", Types.VARCHAR, 30, 0, 0, true, false, null), "VARCHAR(30)",
                l("MySQL castTypeSQL keeps the VARCHAR size"));
        t.equal(my.castTypeSQL("n", null, "INT", Types.INTEGER, 10, 0, 0, true, false, null), "INTEGER",
                l("MySQL castTypeSQL maps JDBC INTEGER"));
        Column read = my.castTypeSQL("team_id", null, "BIGINT", Types.BIGINT, 19, 0, 0, false, false, "0", "ma_teams", "id");
        t.check("team_id".equals(read.getName()) && "BIGINT".equals(read.getType()) && read.isNotnull()
                && "ma_teams".equals(read.getForeignTable()) && "0".equals(read.getDefaultValue()),
                l("MySQL castTypeSQL builds a column with nullability, default and foreign key"));
    }
}
