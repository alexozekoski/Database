package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.dialect.Dialect;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.query.CreatedClause;
import github.alexozk.database.query.Query;
import java.util.Arrays;
import java.util.List;

/**
 * Query builder features the other suites do not reach: every LEFT/RIGHT/INNER join overload, SELECT DISTINCT,
 * placeholder helpers for IN lists, column quoting helpers, GROUP BY position, moving a query to another
 * database, editing a {@link CreatedClause}, and generated keys returned as JSON.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class QueryExtrasTest {

    @Table("qx_teams")
    public static class Team extends ModelSerial<Team> {

        @Column("title") public String title;
    }

    @Table("qx_users")
    public static class User extends ModelSerial<User> {

        @Column("name") public String name;
        @Column("team_id") public Long teamId;
        @Column("age") public Integer age;
    }

    private final TestKit t;
    private final Database db;
    private final String target;

    private QueryExtrasTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("QueryExtrasTest " + target);
        Database db = TestKit.open(args);
        QueryExtrasTest test = new QueryExtrasTest(t, db, target);
        try {
            TestKit.quietly(() -> Migration.drop(db, User.class, Team.class));
            Migration.migrate(db, Team.class, User.class);
            long core = test.team("Core");
            long docs = test.team("Docs");
            test.team("Empty");
            test.user("Ana", core, 30);
            test.user("Bia", core, 25);
            test.user("Caio", docs, 30);
            test.user("Davi", null, 41);

            test.joins();
            test.distinct();
            test.placeholders();
            test.columnHelpers();
            test.groupByPosition();
            test.anotherDatabase();
            test.editedClauses();
            test.generatedKeys();
            test.jsonOrder();
        } finally {
            TestKit.quietly(() -> Migration.drop(db, User.class, Team.class));
            db.tryDisconnect();
        }
        t.done();
    }

    private String l(String text) {
        return target + " " + text;
    }

    private long team(String title) throws Exception {
        Team team = new Team();
        team.setDatabase(db);
        team.title = title;
        team.tryInsert();
        return team.getId();
    }

    private void user(String name, Long team, Integer age) throws Exception {
        User user = new User();
        user.setDatabase(db);
        user.name = name;
        user.teamId = team;
        user.age = age;
        user.tryInsert();
    }

    private Query<?> users() {
        return db.query().table("qx_users");
    }

    // ------------------------------------------------------------------ joins

    private void joins() throws Exception {
        t.equal(users().join("qx_teams", "team_id", "id").tryCount(), 3L, l("join(table, local, foreign) is INNER"));
        t.equal(users().leftJoin("qx_teams", "team_id", "id").tryCount(), 4L, l("leftJoin(table, local, foreign)"));
        t.equal(users().rightJoin("qx_teams", "team_id", "id").tryCount(), 4L,
                l("rightJoin(table, local, foreign) keeps the team without users"));
        t.equal(users().leftJoin(Team.class, "team_id", "id").tryCount(), 4L, l("leftJoin(Class, local, foreign)"));
        t.equal(users().rightJoin(Team.class, "team_id", "id").tryCount(), 4L, l("rightJoin(Class, local, foreign)"));
        t.equal(users().join(Team.class, "team_id", "id").tryCount(), 3L, l("join(Class, local, foreign)"));
        t.equal(users().leftJoin(User.class, Team.class, "team_id", "id").tryCount(), 4L,
                l("leftJoin(Class, Class, local, foreign)"));
        t.equal(users().rightJoin(User.class, Team.class, "team_id", "id").tryCount(), 4L,
                l("rightJoin(Class, Class, local, foreign)"));
        t.equal(users().join(User.class, Team.class, "team_id", "id").tryCount(), 3L,
                l("join(Class, Class, local, foreign)"));
        t.equal(users().join("LEFT", User.class, Team.class, "team_id", "id").tryCount(), 4L,
                l("join(type, Class, Class, local, foreign)"));
        String on = "qx_teams.id = qx_users.team_id AND qx_teams.title = 'Core'";
        t.equal(users().join(Team.class, on).tryCount(), 2L, l("join(Class, raw condition)"));
        t.equal(users().leftJoin(Team.class, on).tryCount(), 4L, l("leftJoin(Class, raw condition)"));
        t.equal(users().rightJoin(Team.class, on).tryCount(), 4L, l("rightJoin(Class, raw condition)"));
        JsonArray names = users().select("qx_users.name", "qx_teams.title").leftJoin("qx_teams", "team_id", "id")
                .orderByAsc("qx_users.name").getAsJsonArray();
        t.equal(names.get(3).getAsJsonObject().get("title").isJsonNull(), true, l("LEFT JOIN fills missing teams with NULL"));
        for (String type : new String[]{"left", "LEFT JOIN", "left outer join", "Left  Outer", "inner", "join", "RIGHT"}) {
            t.succeeds(() -> users().join(type, "qx_users", "qx_teams", "team_id", "id").tryCount(),
                    l("join type accepted: " + type));
        }
        for (String type : new String[]{"SIDEWAYS", "CROSS", "FULL", "NATURAL", "INNER OUTER", "LEFT JOIN x", ""}) {
            t.rejects(IllegalArgumentException.class, () -> users().join(type, "qx_users", "qx_teams", "team_id", "id"),
                    l("join type rejected: '" + type + "'"));
        }
    }

    // ------------------------------------------------------------------ DISTINCT

    private void distinct() throws Exception {
        t.equal(users().select("age").getDistinctAsJsonArray().size(), 3, l("getDistinctAsJsonArray"));
        JsonObject object = users().select("age").getDistinctAsJsonObject();
        t.equal(object.getAsJsonArray("body").size(), 3, l("getDistinctAsJsonObject"));
        t.equal(object.getAsJsonArray("head").get(0).getAsString(), "age", l("getDistinctAsJsonObject head"));
        int[] rows = new int[1];
        users().select("age").where("age", ">", 26).tryExecuteSelectDistinct(result -> {
            while (result.next()) {
                rows[0]++;
            }
        });
        t.equal(rows[0], 2, l("tryExecuteSelectDistinct keeps the WHERE clause"));
        t.equal(users().countDistinct("age"), 3L, l("countDistinct"));
        t.equal(users().tryCountDistinct("team_id"), 2L, l("tryCountDistinct ignores NULL"));
        t.equal(users().where("age", 30).tryCountDistinct("team_id"), 2L, l("tryCountDistinct keeps the WHERE clause"));
        Query<?> keeps = users().select("name");
        keeps.tryCountDistinct("age");
        t.check(keeps.toString().contains("\"name\"") && !keeps.toString().contains("count("),
                l("tryCountDistinct restores the selected columns"));
        t.check(users().select("age").build('C').toString().startsWith("SELECT DISTINCT "), l("build('C') is SELECT DISTINCT"));
    }

    // ------------------------------------------------------------------ IN placeholders

    private void placeholders() throws Exception {
        Object[] values = {"a", new int[]{1, 2}, Arrays.asList(3, 4), new byte[]{9, 9}, null};
        t.equal(Query.buildRawQuery(values), "?, ?, ?, ?, ?, ?, ?", l("buildRawQuery expands arrays and lists, not byte[]"));
        Object[] flat = Query.buildRaw(values);
        t.equal(flat.length, 7, l("buildRaw flattens to one value per placeholder"));
        t.check("a".equals(flat[0]) && Integer.valueOf(1).equals(flat[1]) && Integer.valueOf(4).equals(flat[4])
                && flat[5] instanceof byte[] && flat[6] == null, l("buildRaw keeps the order"));
        t.equal(Query.buildRawQuery(), "", l("buildRawQuery() is empty"));
        List<Integer> ages = Arrays.asList(25, 41);
        t.equal(users().whereRaw("age IN (" + Query.buildRawQuery(ages) + ")", Query.buildRaw(ages)).tryCount(), 2L,
                l("buildRawQuery + buildRaw build an IN list"));
    }

    // ------------------------------------------------------------------ column helpers

    private void columnHelpers() {
        Dialect d = db.getDialect();
        String q = String.valueOf(d.carrot());
        t.equal(Query.parseColumn("qx_users", "name", d), q + "qx_users" + q + "." + q + "name" + q,
                l("parseColumn(table, column)"));
        t.equal(Query.parseColumn(null, "*", d), "*", l("parseColumn(null, *)"));
        t.equal(Query.parseColumn("qx_users", "*", d), q + "qx_users" + q + ".*", l("parseColumn(table, *)"));
        t.equal(Query.parseColumn("ignored", "other.col", d), q + "other" + q + "." + q + "col" + q,
                l("parseColumn keeps an explicit table"));
        t.check(Query.parseColumn("t", null, d) == null, l("parseColumn(table, null) is null"));
        t.equal(users().parseColumn(Team.class, "title"), q + "qx_teams" + q + "." + q + "title" + q,
                l("parseColumn(Class, column)"));
        t.equal(users().parseColumn("qx_teams", "title"), q + "qx_teams" + q + "." + q + "title" + q,
                l("parseColumn(table, column) with the query dialect"));
        t.rejects(IllegalArgumentException.class, () -> Query.parseColumn("qx_users", "name\"; DROP TABLE qx_users; --", d)
                .toString(), l("parseColumn rejects unsafe names"));
    }

    // ------------------------------------------------------------------ GROUP BY position

    private void groupByPosition() throws Exception {
        t.equal(users().select("age").groupBy(1).getAsJsonArray().size(), 3, l("groupBy(Integer) groups by position"));
        t.equal(users().select("age").groupBy(1L).getAsJsonArray().size(), 3, l("groupBy(Long) groups by position"));
        t.check(users().select("age").groupBy(1).toString().endsWith("GROUP BY 1"), l("a position is rendered as a number"));
    }

    // ------------------------------------------------------------------ setDatabase

    private void anotherDatabase() throws Exception {
        SQLite other = TestKit.memory();
        try {
            other.tryExecuteVoid("CREATE TABLE qx_users (id INTEGER PRIMARY KEY, name TEXT, team_id INTEGER, age INTEGER)");
            other.tryExecuteUpdate("INSERT INTO qx_users (name, age) VALUES ('Zed', 99)");
            Query<?> query = users().where("age", ">", 40);
            t.equal(query.tryCount(), 1L, l("query runs on its database"));
            query.setDatabase(other);
            t.check(query.getDatabase() == other, l("setDatabase changes the database"));
            t.equal(query.getAsJsonArray().get(0).getAsJsonObject().get("name").getAsString(), "Zed",
                    l("after setDatabase the query runs on the other database"));
        } finally {
            other.tryDisconnect();
        }
    }

    // ------------------------------------------------------------------ CreatedClause

    private void editedClauses() throws Exception {
        CreatedClause clause = new CreatedClause("age", "=", 30);
        t.equal(users().where(clause).tryCount(), 2L, l("a column clause renders column = ?"));
        clause.setOperator(">");
        clause.setParameters(new Object[]{26});
        t.equal(users().where(clause).tryCount(), 3L, l("setOperator and setParameters change the clause"));
        clause.setQuery("name");
        clause.setOperator("=");
        clause.setParameters(new Object[]{"Ana"});
        t.equal(users().where(clause).tryCount(), 1L, l("setQuery changes the column"));
        clause.setOperator("= 'x' OR 1=1 --");
        t.rejects(IllegalArgumentException.class, () -> users().where(clause).tryCount(),
                l("an injected operator set on a clause is rejected when rendered"));
        CreatedClause raw = CreatedClause.raw("age BETWEEN ? AND ?", 20, 26);
        t.check(raw.isRaw(), l("CreatedClause.raw is raw"));
        t.equal(users().where(raw).tryCount(), 1L, l("a raw clause binds its parameters"));
        t.equal(raw.getParameters().length, 2, l("getParameters"));
    }

    // ------------------------------------------------------------------ generated keys

    private void generatedKeys() throws Exception {
        JsonObject keys = db.tryExecuteReturnigGeneratedKeysAsJson("INSERT INTO qx_teams (title) VALUES ('Ops')");
        long last = db.query().table("qx_teams").where("title", "Ops").getAsJsonArray().get(0).getAsJsonObject()
                .get("id").getAsLong();
        t.check(keys.size() > 0, l("tryExecuteReturnigGeneratedKeysAsJson(sql) returns the generated key"));
        t.check(keys.entrySet().stream().anyMatch(e -> e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber() && e.getValue().getAsLong() == last),
                l("the returned key is the new id") + " " + keys);

        JsonObject withParams = db.tryExecuteReturnigGeneratedKeysAsJson("INSERT INTO qx_teams (title) VALUES (?)", "QA");
        long qa = db.query().table("qx_teams").where("title", "QA").getAsJsonArray().get(0).getAsJsonObject()
                .get("id").getAsLong();
        t.check(withParams.entrySet().stream().anyMatch(e -> e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber() && e.getValue().getAsLong() == qa),
                l("tryExecuteReturnigGeneratedKeysAsJson(sql, params) returns the new id") + " " + withParams);

        long[] fromCallback = new long[1];
        db.tryExecuteReturnigGeneratedKeys(result -> {
            if (result != null && result.next()) {
                // SQLite returns last_insert_rowid(); PostgreSQL returns the whole row (RETURNING *)
                int column = 1;
                for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
                    if ("id".equalsIgnoreCase(result.getMetaData().getColumnLabel(i))) {
                        column = i;
                    }
                }
                fromCallback[0] = result.getLong(column);
            }
        }, "INSERT INTO qx_teams (title) VALUES ('Sales')");
        t.check(fromCallback[0] > qa, l("tryExecuteReturnigGeneratedKeys(callback, sql) passes the keys"));

        t.check(db.executeReturnigGeneratedKeysAsJson("INSERT INTO qx_missing (x) VALUES (1)") == null,
                l("executeReturnigGeneratedKeysAsJson returns null on error"));
        t.check(db.executeReturnigGeneratedKeysAsJson("INSERT INTO qx_missing (x) VALUES (?)", 1) == null,
                l("executeReturnigGeneratedKeysAsJson(sql, params) returns null on error"));
        t.equal(db.query().table("qx_teams").tryCount(), 6L, l("connection usable after the failed inserts"));
    }

    // ------------------------------------------------------------------ QueryModel.orderBy(JsonObject)

    private void jsonOrder() throws Exception {
        List<String> names = Arrays.asList(db.query(User.class)
                .orderBy(JsonParser.parseString("{\"age\":\"desc\",\"name\":\"asc\"}").getAsJsonObject())
                .tryGet().getColumn(String.class, "name"));
        t.equal(names, Arrays.asList("Davi", "Ana", "Caio", "Bia"), l("QueryModel.orderBy(JsonObject)"));
    }
}
