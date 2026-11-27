package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.query.QueryModel;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

/**
 * {@code QueryModel.query(JsonObject)}: select, where (values, IN, NULL, operators, {@code and}/{@code or} groups,
 * arrays), orderBy, groupBy, limit/offset and page/pageSize, joins, and the client-input rules: only selectable model
 * columns and allowed tables, values always bound, and everything that cannot be applied left out with a warning.
 */
public final class QueryModelJsonTest {

    @Table("json_people")
    public static class Person extends ModelSerial<Person> {

        @Column("name")
        public String name;

        @Column("email")
        public String email;

        @Column("age")
        public Integer age;

        @Column("city")
        public String city;

        @Column("active")
        public Boolean active;

        @Column("team_id")
        public Long teamId;

        @Column(value = "password", select = false)
        public String password;
    }

    /** The same table seen through a model that declares {@code team_id} as a foreign key to {@code json_teams}. */
    @Table("json_people")
    public static class Member extends ModelSerial<Member> {

        @Column("name")
        public String name;

        @Column(value = "team_id", foreign = "json_teams", key = "id")
        public Long teamId;
    }

    @Table("json_teams")
    public static class Team extends ModelSerial<Team> {

        @Column("title")
        public String title;
    }

    private final TestKit t;
    private final SQLite db;

    private QueryModelJsonTest(TestKit t, SQLite db) {
        this.t = t;
        this.db = db;
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("QueryModelJsonTest");
        SQLite db = TestKit.memory();
        QueryModelJsonTest test = new QueryModelJsonTest(t, db);
        try {
            Migration.migrate(db, Person.class);
            db.tryExecuteVoid("CREATE TABLE json_teams (id INTEGER PRIMARY KEY, title TEXT)");
            db.tryExecuteUpdate("INSERT INTO json_teams (id, title) VALUES (1, 'Core'), (2, 'Docs')");
            db.tryExecuteVoid("CREATE TABLE json_badges (team_id INTEGER, label TEXT)");
            db.tryExecuteUpdate("INSERT INTO json_badges (team_id, label) VALUES (1, 'gold')");
            test.seed("Ana", "ana@example.com", 31, "Recife", true, 1L);
            test.seed("Bruno", null, 17, "Natal", false, 1L);
            test.seed("Carla", "carla@example.com", 45, "Recife", true, 2L);
            test.seed("Davi", "davi@example.com", 22, "Salvador", true, null);
            test.seed("Elisa", null, 38, "Natal", false, null);

            test.select();
            test.where();
            test.ignoredFilters();
            test.ordering();
            test.paging();
            test.joins();
            test.safety();
        } finally {
            db.tryDisconnect();
        }
        t.done();
    }

    private void seed(String name, String email, int age, String city, boolean active, Long team) throws Exception {
        Person person = new Person();
        person.setDatabase(db);
        person.name = name;
        person.email = email;
        person.age = age;
        person.city = city;
        person.active = active;
        person.teamId = team;
        person.password = "secret-" + name;
        person.tryInsert();
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    /** The warnings printed while the action runs. */
    private static String warnings(TestKit.ThrowingRunnable action) throws Exception {
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, "UTF-8"));
        try {
            action.run();
        } finally {
            System.setErr(original);
        }
        return captured.toString("UTF-8");
    }

    private QueryModel<Person> query(String text) {
        return db.query(Person.class).query(json(text));
    }

    private ModelList<Person> run(String text) throws Exception {
        return query(text).tryGet();
    }

    /** Names of the people a query returns, ordered by name unless the JSON orders them. */
    private String names(String text) throws Exception {
        JsonObject request = json(text);
        if (!request.has("orderBy")) {
            request.addProperty("orderBy", "name");
        }
        StringBuilder sb = new StringBuilder();
        for (Person person : db.query(Person.class).allowJsonJoins("json_teams", "json_badges").query(request).tryGet()) {
            sb.append(sb.length() == 0 ? "" : ",").append(person.name);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ select

    private void select() throws Exception {
        Person all = db.query(Person.class).where("name", "Ana").tryFirst();
        t.equal(all.password, null, "select=false columns are never loaded");
        t.equal(query("{\"select\":[\"name\",\"age\"],\"where\":{\"name\":\"Ana\"}}").getAsJsonArray().toString(),
                "[{\"name\":\"Ana\",\"age\":31}]", "select returns only the requested columns");
        t.equal(query("{\"select\":\"city\",\"limit\":1}").getAsJsonArray().get(0).getAsJsonObject().keySet().toString(), "[city]",
                "select accepts a single column");
        ModelList<Person> partial = run("{\"select\":[\"name\"],\"where\":{\"city\":\"Natal\"},\"orderBy\":\"name\"}");
        t.check(partial.size() == 2 && "Bruno".equals(partial.get(0).name) && partial.get(0).city == null,
                "a partial select still maps into models");
        String[] warned = new String[1];
        warned[0] = warnings(() -> t.equal(query("{\"select\":[\"name\",\"upper(email)\",\"password\"],\"limit\":1}")
                .getAsJsonArray().get(0).getAsJsonObject().keySet().toString(), "[name]",
                "select leaves out expressions and select=false columns"));
        t.check(warned[0].contains("upper(email)") && warned[0].contains("password"), "each column left out of select is warned | " + warned[0]);
        t.check(query("{\"select\":[\"count(*)\"]}").toString().startsWith("SELECT \"json_people\".\"name\", \"json_people\".\"email\""),
                "select with no valid column keeps the default columns");
        JsonArray columns = JsonParser.parseString("[\"name\",\"not_a_column\"]").getAsJsonArray();
        t.check(db.query(Person.class).select(columns).toString().startsWith("SELECT \"json_people\".\"name\" FROM"),
                "select(JsonArray) keeps only model columns");
    }

    // ------------------------------------------------------------------ where

    private void where() throws Exception {
        t.equal(names("{\"where\":{\"name\":\"Carla\"}}"), "Carla", "column: value is =");
        t.equal(names("{\"where\":{\"name\":\"Ana\",\"city\":\"Recife\"}}"), "Ana", "every entry of a where object must match (AND)");
        t.equal(names("{\"where\":{\"name\":\"Ana\",\"city\":\"Natal\"}}"), "", "two entries that do not both match find nothing");
        t.equal(names("{\"where\":{\"active\":false}}"), "Bruno,Elisa", "a boolean value");
        t.equal(names("{\"where\":{\"team_id\":1}}"), "Ana,Bruno", "a number value");
        t.equal(names("{\"where\":{\"email\":null}}"), "Bruno,Elisa", "column: null is IS NULL");
        t.equal(names("{\"where\":{\"email\":{\"null\":true}}}"), "Bruno,Elisa", "{\"null\": true} is IS NULL");
        t.equal(names("{\"where\":{\"email\":{\"null\":false}}}"), "Ana,Carla,Davi", "{\"null\": false} is IS NOT NULL");
        t.equal(names("{\"where\":{\"city\":[\"Natal\",\"Salvador\"]}}"), "Bruno,Davi,Elisa", "column: [values] is IN");
        t.equal(names("{\"where\":{\"city\":[]}}"), "", "an empty list matches nothing");
        t.equal(names("{\"where\":{\"age\":{\">=\":38}}}"), "Carla,Elisa", ">=");
        t.equal(names("{\"where\":{\"age\":{\">\":20,\"<\":40}}}"), "Ana,Davi,Elisa", "two operators on one column must both match");
        t.equal(names("{\"where\":{\"age\":{\"between\":[20,35]}}}"), "Ana,Davi", "between [a, b]");
        t.equal(names("{\"where\":{\"name\":{\"like\":\"%a\"}}}"), "Ana,Carla,Elisa", "like");
        t.equal(names("{\"where\":{\"name\":{\"NOT LIKE\":\"%a\"}}}"), "Bruno,Davi", "NOT LIKE (operators are case-insensitive)");
        t.equal(names("{\"where\":{\"city\":{\"in\":[\"Recife\"]}}}"), "Ana,Carla", "in [values]");
        t.equal(names("{\"where\":{\"city\":{\"not in\":[\"Recife\"]}}}"), "Bruno,Davi,Elisa", "not in [values]");
        t.equal(names("{\"where\":{\"city\":{\"!=\":\"Recife\"}}}"), "Bruno,Davi,Elisa", "!= (and <>)");
        t.equal(names("{\"where\":{\"city\":{\"<>\":\"Recife\"}}}"), "Bruno,Davi,Elisa", "<>");
        t.equal(names("{\"where\":{\"or\":[{\"city\":\"Salvador\"},{\"age\":{\">\":40}}]}}"), "Carla,Davi", "\"or\": [conditions]");
        t.equal(names("{\"where\":{\"or\":{\"city\":\"Salvador\",\"age\":{\">\":40}}}}"), "Carla,Davi",
                "\"or\": {alternatives}");
        t.equal(names("{\"where\":{\"active\":false,\"or\":[{\"city\":\"Natal\"},{\"age\":{\"<\":18}}]}}"), "Bruno,Elisa",
                "an or group is combined with the other entries by AND");
        t.equal(names("{\"where\":{\"or\":[{\"and\":[{\"city\":\"Recife\"},{\"age\":{\"<\":40}}]},{\"name\":\"Elisa\"}]}}"),
                "Ana,Elisa", "and groups inside or groups");
        t.equal(names("{\"where\":{\"or\":[{\"city\":\"Recife\",\"age\":{\"<\":40}},{\"name\":\"Elisa\"}]}}"), "Ana,Elisa",
                "an object inside an or group must match as a whole");
        t.equal(names("{\"where\":[{\"city\":\"Natal\"},{\"age\":{\">\":20}}]}"), "Elisa", "where: [conditions] must all match");
        t.equal(names("{\"where\":{\"or\":[{\"or\":[{\"name\":\"Ana\"},{\"name\":\"Bruno\"}]},{\"name\":\"Carla\"}]}}"),
                "Ana,Bruno,Carla", "nested or groups");
        t.equal(db.query(Person.class).where(json("{\"city\":\"Natal\",\"active\":false}")).tryCount(), 2L, "where(JsonObject)");
    }

    private void ignoredFilters() throws Exception {
        String[] result = new String[1];
        String warned = warnings(() -> result[0] = names("{\"where\":{\"nmae\":\"Ana\"}}"));
        t.equal(result[0], "Ana,Bruno,Carla,Davi,Elisa", "an unknown column is left out of the filter");
        t.check(warned.contains("WARNING") && warned.contains("nmae") && warned.contains("json_people"),
                "an unknown column is warned with its name and table | " + warned.trim());
        warned = warnings(() -> result[0] = names("{\"where\":{\"password\":\"secret-Ana\"}}"));
        t.check(result[0].split(",").length == 5 && warned.contains("password"), "a select=false column cannot be filtered on");
        warned = warnings(() -> result[0] = names("{\"where\":{\"age\":\"abc\"}}"));
        t.check(result[0].split(",").length == 5 && warned.contains("abc") && warned.contains("Integer"),
                "a value of the wrong type is left out with a warning | " + warned.trim());
        warned = warnings(() -> result[0] = names("{\"where\":{\"age\":{\"= 1 OR 1=1 --\":1}}}"));
        t.check(result[0].split(",").length == 5 && warned.contains("not accepted"), "an operator the dialect does not accept is left out");
        warned = warnings(() -> result[0] = names("{\"where\":{\"email\":{\"is null\":true}}}"));
        t.check(warned.contains("null\": true"), "IS NULL written as an operator points to {\"null\": true}");
        warned = warnings(() -> result[0] = names("{\"where\":{\"age\":{\"between\":[1,2,3]}}}"));
        t.check(result[0].split(",").length == 5 && warned.contains("two values"), "between with three values is left out");
        warned = warnings(() -> result[0] = names("{\"where\":{\"city\":[\"Natal\",{\"x\":1}]}}"));
        t.check(result[0].split(",").length == 5 && warned.contains("plain values"), "a list with an object is left out");
        warned = warnings(() -> result[0] = names("{\"where\":{\"name\":{\"like\":[\"a\"]}}}"));
        t.check(result[0].split(",").length == 5 && warned.contains("one value"), "like with a list is left out");
        warned = warnings(() -> result[0] = names("{\"where\":{\"email\":{\"null\":\"yes\"}}}"));
        t.check(warned.contains("true or false"), "\"null\" must be a boolean");
        warned = warnings(() -> result[0] = names("{\"where\":\"name\"}"));
        t.check(result[0].split(",").length == 5 && warned.contains("where expects"), "where must be an object or an array");
        warned = warnings(() -> result[0] = names("{\"where\":{\"or\":\"x\"}}"));
        t.check(warned.contains("\"or\" expects"), "or must be an array or an object");
        warned = warnings(() -> result[0] = names("{\"where\":{\"nmae\":\"Ana\",\"city\":\"Natal\"}}"));
        t.equal(result[0], "Bruno,Elisa", "the valid entries of a where still apply when one is left out");
        warned = warnings(() -> result[0] = names("{\"city\":\"Recife\"}"));
        t.check(result[0].split(",").length == 5 && warned.contains("unknown key"), "a top-level key that is not a clause is warned, not a filter");
        t.equal(warnings(() -> names("{\"where\":{\"name\":\"Ana\"},\"orderBy\":\"-age\",\"limit\":1}")), "",
                "a valid query prints no warning");
    }

    // ------------------------------------------------------------------ order and group

    private void ordering() throws Exception {
        t.equal(names("{\"orderBy\":\"-age\",\"limit\":2}"), "Carla,Elisa", "\"-column\" orders descending");
        t.equal(names("{\"orderBy\":[\"city\",\"-age\"]}"), "Elisa,Bruno,Carla,Ana,Davi", "an array of columns");
        t.equal(names("{\"orderBy\":{\"age\":\"desc\"},\"limit\":1}"), "Carla", "{\"column\": \"desc\"}");
        t.equal(names("{\"orderBy\":[{\"city\":\"asc\"},\"+age\"]}"), "Bruno,Elisa,Ana,Carla,Davi", "objects inside the array, and \"+column\"");
        String[] result = new String[1];
        String warned = warnings(() -> result[0] = names("{\"orderBy\":{\"name\":\"desc; DROP TABLE json_people\"},\"limit\":1}"));
        t.check(warned.contains("asc\" or \"desc"), "an unknown direction is left out with a warning");
        t.check(!query("{\"orderBy\":[\"lower(name)\",\"password\"]}").toString().contains("ORDER BY"),
                "orderBy leaves out expressions and select=false columns");
        t.equal(query("{\"select\":[\"city\"],\"groupBy\":\"city\"}").getAsJsonArray().size(), 3, "groupBy collapses rows");
        t.equal(query("{\"select\":[\"city\"],\"group_by\":[\"city\"]}").getAsJsonArray().size(), 3, "group_by and an array also work");
        t.check(!query("{\"groupBy\":[\"lower(city)\",\"password\"]}").toString().contains("GROUP BY"),
                "groupBy leaves out expressions and select=false columns");
        t.equal(names("{\"orderBy\":{\"age\":\"asc\"},\"limit\":1}"), "Bruno", "db.query(...).orderBy(JsonObject) format");
        t.equal(db.query(Person.class).orderBy(json("{\"age\":\"desc\"}")).tryFirst().name, "Carla", "orderBy(JsonObject)");
    }

    // ------------------------------------------------------------------ paging

    private void paging() throws Exception {
        t.equal(names("{\"orderBy\":\"age\",\"limit\":2,\"offset\":1}"), "Davi,Ana", "limit + offset");
        t.equal(names("{\"orderBy\":\"age\",\"page\":2,\"pageSize\":2}"), "Ana,Elisa", "page 2 of size 2");
        t.equal(names("{\"orderBy\":\"age\",\"page\":3,\"page_size\":2}"), "Carla", "the last page");
        t.equal(names("{\"orderBy\":\"age\",\"page\":9,\"pageSize\":2}"), "", "a page after the end is empty");
        t.equal(names("{\"orderBy\":\"age\",\"limit\":\"3\"}"), "Bruno,Davi,Ana", "a limit given as digits");
        String[] result = new String[1];
        String warned = warnings(() -> result[0] = names("{\"limit\":\"abc\"}"));
        t.check(result[0].split(",").length == 5 && warned.contains("limit"), "a limit that is not a number is left out");
        warned = warnings(() -> result[0] = names("{\"limit\":-1}"));
        t.check(result[0].split(",").length == 5 && warned.contains("at least 0"), "a negative limit is left out");
        warned = warnings(() -> result[0] = names("{\"limit\":2.5}"));
        t.check(result[0].split(",").length == 5 && warned.contains("whole number"), "a fractional limit is left out");
        warned = warnings(() -> result[0] = names("{\"page\":2}"));
        t.check(result[0].split(",").length == 5 && warned.contains("go together"), "page without pageSize is left out");
        warned = warnings(() -> result[0] = names("{\"page\":0,\"pageSize\":2}"));
        t.check(result[0].split(",").length == 5 && warned.contains("at least 1"), "page 0 is left out (pages start at 1)");
        warned = warnings(() -> result[0] = names("{\"orderBy\":\"age\",\"page\":1,\"pageSize\":1,\"limit\":4}"));
        t.check("Bruno".equals(result[0]) && warned.contains("replaced"), "page and pageSize win over limit, with a warning");
        t.equal(db.query(Person.class).limit(2, json("{\"limit\":100}")).tryGet().size(), 2, "limit(max, json) caps the limit");
        t.equal(db.query(Person.class).limit(2, json("{\"page\":1,\"pageSize\":10}")).tryGet().size(), 2, "limit(max, json) caps pageSize");
        t.equal(db.query(Person.class).limit(3, json("{}")).tryGet().size(), 3, "limit(max, json) applies max when no limit is asked");
        t.equal(db.query(Person.class).limit(0, json("{\"limit\":4}")).tryGet().size(), 4, "limit(0, json) has no cap");
    }

    // ------------------------------------------------------------------ joins

    private void joins() throws Exception {
        t.equal(names("{\"join\":{\"table\":\"json_teams\",\"on\":{\"team_id\":\"id\"}}}"), "Ana,Bruno,Carla",
                "an inner join with on: {local: joined}");
        t.equal(names("{\"join\":{\"table\":\"json_teams\",\"type\":\"left\",\"on\":{\"team_id\":\"id\"}}}").split(",").length, 5,
                "type: left");
        t.equal(names("{\"join\":[{\"table\":\"json_teams\",\"on\":{\"team_id\":\"id\"}},"
                + "{\"table\":\"json_badges\",\"on\":{\"json_teams.id\":\"team_id\"}}]}"), "Ana,Bruno",
                "a later join may use a table joined before it");
        t.equal(names("{\"join\":{\"table\":\"json_teams\",\"on\":{\"team_id\":\"id\",\"json_people.team_id\":\"id\"}}}"),
                "Ana,Bruno,Carla", "several pairs in on must all match");
        t.equal(names("{\"join\":{\"table\":\"json_teams\",\"on\":{\"team_id\":\"id\"}},\"where\":{\"city\":\"Recife\"}}"),
                "Ana,Carla", "a join with a filter");
        String teams = "{\"join\":{\"table\":\"json_teams\",\"on\":{\"team_id\":\"id\"}}}";
        t.equal(db.query(Member.class).query(json(teams)).tryGet().size(), 3, "a foreign-key table of the model can be joined");
        t.equal(db.query(Person.class).allowJsonJoins(Team.class).query(json(teams)).tryGet().size(), 3,
                "allowJsonJoins(Class) allows the model's table");
        String[] warned = new String[1];
        warned[0] = warnings(() -> t.check(!db.query(Person.class).query(json(teams)).toString().contains("JOIN"),
                "a join to a table the model does not reference is left out"));
        t.check(warned[0].contains("not allowed"), "the refused join is warned");
        t.check(!db.query(Person.class).allowJsonJoins("json_badges").query(json(teams)).toString().contains("JOIN"),
                "allowJsonJoins only opens the listed tables");
        for (String join : new String[]{
            "{\"table\":\"sqlite_master\",\"on\":{\"name\":\"name\"}}",
            "{\"table\":\"json_teams\",\"on\":{\"password\":\"title\"}}",
            "{\"table\":\"json_teams\",\"on\":{\"lower(name)\":\"title\"}}",
            "{\"table\":\"json_teams\",\"on\":{\"team_id\":\"id; DROP TABLE json_people\"}}",
            "{\"table\":\"json_teams\",\"on\":{\"team_id\":\"json_teams.id\"}}",
            "{\"table\":\"json_teams\",\"on\":{\"sqlite_master.rootpage\":\"id\"}}",
            "{\"table\":\"json_teams\",\"on\":\"json_teams.id = json_people.team_id\"}",
            "{\"table\":\"json_teams\",\"on\":{}}",
            "{\"table\":\"json_teams\",\"type\":\"cross\",\"on\":{\"team_id\":\"id\"}}",
            "{\"on\":{\"team_id\":\"id\"}}"}) {
            String sql = db.query(Person.class).allowJsonJoins("json_teams").query(json("{\"join\":" + join + "}")).toString();
            t.check(!sql.contains("JOIN"), "join left out: " + join);
        }
        t.equal(db.query(Person.class).tryCount(), 5L, "table intact after the refused joins");
    }

    // ------------------------------------------------------------------ safety

    private void safety() throws Exception {
        String sql = query("{\"where\":{\"age\":{\"= 1 OR 1=1 --\":1}}}").toString();
        t.check(!sql.contains("OR 1=1"), "an injected operator never reaches the SQL text");
        t.equal(run("{\"where\":{\"name\":\"x' OR '1'='1\"}}").size(), 0, "values are always bound");
        t.equal(run("{\"where\":{\"name\":{\"like\":\"%' OR '1'='1\"}}}").size(), 0, "operator values are bound too");
        t.equal(db.query(Person.class).tryCount(), 5L, "table intact after hostile JSON");
        t.equal(db.query(Person.class).query(null).tryCount(), 5L, "query(null) is a no-op");
        t.equal(db.query(Person.class).query(new JsonObject()).tryCount(), 5L, "query({}) is a no-op");
    }
}
