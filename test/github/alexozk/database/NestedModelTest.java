package github.alexozk.database;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.io.File;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Models inside models, and every cast: foreign keys ({@code foreignKey}/{@code foreign}) loaded from the database,
 * models stored as JSON text, arrays and lists of both, {@code foreignInsert}/{@code foreignUpdate}, filling from
 * JSON, references that form cycles or long chains, references to rows that do not exist, {@code join = true}, and
 * arrays of every supported type.
 *
 * <p>Besides correctness it checks the two things nested models make expensive: the depth of the Java stack (deep
 * chains and cycles must not throw {@link StackOverflowError}) and the number of queries (a list must not run one
 * query per row for the same referenced model). Every check states the expected behaviour; a failure is a flaw of the
 * library and says what happened. Each check is isolated.</p>
 *
 * <p>Arguments: none for SQLite, {@code postgres} or {@code mysql} as in {@link TestKit#open(String[])}.</p>
 */
public final class NestedModelTest {

    @Table("nm_teams")
    public static class Team extends ModelSerial<Team> {

        @Column("name")
        public String name;
    }

    /** Stored as JSON text inside its owner. */
    public static class Geo extends Model<Geo> {

        @Column("lat")
        public Double lat;

        @Column("lng")
        public Double lng;
    }

    /** Stored as JSON text inside its owner, with another model inside. */
    public static class Address extends Model<Address> {

        @Column("street")
        public String street;

        @Column("city")
        public String city;

        @Column("geo")
        public Geo geo;
    }

    /** A model that contains a model of its own type, stored as JSON text. */
    public static class Tree extends Model<Tree> {

        @Column("label")
        public String label;

        @Column("child")
        public Tree child;
    }

    @Table("nm_people")
    public static class Person extends ModelSerial<Person> {

        @Column("name")
        public String name;

        @Column(value = "team_id", foreignKey = Team.class)
        public Team team;

        @Column(value = "boss_id", foreignKey = Person.class)
        public Person boss;

        @Column("address")
        public Address address;

        @Column(value = "history", listType = Address.class)
        public List<Address> history;

        @Column(value = "new_team_id", foreignKey = Team.class, foreignInsert = true, foreignUpdate = true)
        public Team newTeam;
    }

    @Table("nm_squads")
    public static class Squad extends ModelSerial<Squad> {

        @Column("name")
        public String name;

        @Column(value = "teams", foreignKey = Team.class)
        public Team[] teams;

        @Column(value = "members", foreignKey = Team.class, listType = Team.class)
        public List<Team> members;

        @Column(value = "fresh", foreignKey = Team.class, foreignInsert = true)
        public Team[] fresh;

        @Column(value = "picked", foreignKey = Team.class, foreignOnlyObject = false)
        public Team[] picked;
    }

    @Table("nm_snapshots")
    public static class Snapshot extends ModelSerial<Snapshot> {

        @Column("team")
        public Team team;

        @Column("copies")
        public Team[] copies;
    }

    /** The same columns as {@link Person#team}, on a table created without a foreign key constraint. */
    @Table("nm_loose")
    public static class Loose extends ModelSerial<Loose> {

        @Column("name")
        public String name;

        @Column(value = "team_id", foreignKey = Team.class)
        public Team team;
    }

    @Table("nm_holders")
    public static class Holder extends ModelSerial<Holder> {

        @Column("tree")
        public Tree tree;
    }

    @Table("nm_joined")
    public static class Joined extends ModelSerial<Joined> {

        @Column("name")
        public String name;

        @Column(value = "team_id", foreignKey = Team.class, join = true)
        public Team team;
    }

    public enum Color {
        RED, GREEN
    }

    @Table("nm_casts")
    public static class Casts extends ModelSerial<Casts> {

        @Column("ints")
        public int[] ints;

        @Column("longs")
        public long[] longs;

        @Column("doubles")
        public double[] doubles;

        @Column("bools")
        public boolean[] bools;

        @Column("chars")
        public char[] chars;

        @Column("shorts")
        public short[] shorts;

        @Column("floats")
        public float[] floats;

        @Column("boxed")
        public Integer[] boxed;

        @Column("strings")
        public String[] strings;

        @Column("colors")
        public Color[] colors;

        @Column("dates")
        public java.util.Date[] dates;

        @Column("stamps")
        public java.sql.Timestamp[] stamps;

        @Column("days")
        public java.sql.Date[] days;

        @Column("times")
        public java.sql.Time[] times;

        @Column(value = "long_list", listType = Long.class)
        public List<Long> longList;

        @Column(value = "bool_list", listType = Boolean.class)
        public List<Boolean> boolList;

        @Column(value = "color_list", listType = Color.class)
        public List<Color> colorList;

        @Column(value = "json_list", listType = JsonObject.class)
        public List<JsonObject> jsonList;

        @Column("objects")
        public JsonObject[] objects;

        @Column("array")
        public com.google.gson.JsonArray array;

        @Column("letter")
        public Character letter;

        @Column("prim_int")
        public int primInt;

        @Column("prim_bool")
        public boolean primBool;

        @Column("prim_double")
        public double primDouble;

        @Column("prim_char")
        public char primChar;

        @Column("trees")
        public Tree[] trees;
    }

    private static final String[] TABLES = {"nm_squads", "nm_snapshots", "nm_loose", "nm_holders", "nm_joined",
        "nm_casts", "nm_people", "nm_teams"};

    private final TestKit t;
    private final Database db;
    private final String[] args;
    private final File file;
    private final String target;
    private final AtomicInteger queries = new AtomicInteger();
    private final java.util.Map<Database, Long> ownPids = new java.util.IdentityHashMap<>();
    private Team core;
    private Team docs;

    private NestedModelTest(TestKit t, Database db, String[] args, File file) {
        this.t = t;
        this.db = db;
        this.args = args;
        this.file = file;
        this.target = TestKit.target(args);
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("NestedModelTest " + target);
        File file = "sqlite".equals(target) ? TestKit.tempFile("nested", ".db") : null;
        Database db = file != null ? TestKit.file(file) : TestKit.open(args);
        NestedModelTest test = new NestedModelTest(t, db, args, file);
        DatabaseListener previous = Database.DEFAULT_LISTENER;
        try {
            test.dropTables();
            warmUp();
            MaliciousInputTest.warnings(() -> {
                Migration.migrate(db, Team.class, Person.class, Snapshot.class, Holder.class, Casts.class);
                return null;
            });
            Database.DEFAULT_LISTENER = (query, database) -> test.queries.incrementAndGet();
            test.core = test.team("core");
            test.docs = test.team("docs");
            test.foreignKeys();
            test.jsonModels();
            test.fromJson();
            test.foreignArrays();
            test.missingRows();
            test.hooks();
            test.cyclesAndChains();
            test.queryCount();
            test.deepJsonModels();
            test.joins();
            test.casts();
            test.threads();
        } finally {
            Database.DEFAULT_LISTENER = previous;
            TestKit.quietly(test::dropTables);
            TestKit.quietly(db::tryDisconnect);
        }
        t.done();
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Initializes the exception classes of JDBC and of the drivers before any check can overflow the stack: a class
     * whose static initializer first runs during a {@link StackOverflowError} stays broken for the rest of the JVM
     * ({@code NoClassDefFoundError: Could not initialize class java.sql.SQLException}), which would fail every later
     * suite. This is one more reason why the overflows reported by this suite are serious.
     */
    private static void warmUp() {
        new java.sql.SQLException("warm up").setNextException(new java.sql.SQLException("next"));
        new java.sql.SQLWarning("warm up").setNextWarning(new java.sql.SQLWarning("next"));
        for (String name : new String[]{"org.postgresql.util.PSQLException", "org.postgresql.util.PSQLWarning",
            "org.postgresql.util.ServerErrorMessage", "org.sqlite.SQLiteException", "java.sql.SQLTimeoutException"}) {
            try {
                Class.forName(name, true, NestedModelTest.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError absent) {
                // a driver that is not on the class path is not used either
            }
        }
    }

    private boolean postgres() {
        return "postgres".equals(target);
    }

    /**
     * A connection of its own for a check that may overflow the stack while reading: an error thrown in the middle of
     * the driver's I/O can leave a connection unusable, and it must not take the other checks with it.
     */
    private Database own() throws Exception {
        Database connection = file != null ? TestKit.file(file) : TestKit.open(args);
        if (file == null) {
            ownPids.put(connection, connection.tryExecuteAsJson(postgres() ? "SELECT pg_backend_pid() AS p" : "SELECT CONNECTION_ID() AS p")
                    .get(0).getAsJsonObject().get("p").getAsLong());
        }
        return connection;
    }

    /**
     * Ends a connection of {@link #own()}: the server closes it (so it holds no lock on the tables, even when it was
     * left unusable in the middle of a read), and the client side is closed without waiting.
     */
    private void discard(Database connection) {
        Long pid = ownPids.remove(connection);
        if (pid != null) {
            TestKit.quietly(() -> {
                if (postgres()) {
                    db.tryExecuteAsJsonObject("SELECT pg_terminate_backend(?)", pid.intValue());
                } else {
                    db.tryExecuteVoid("KILL " + pid);
                }
            });
        }
        Thread closer = new Thread(() -> TestKit.quietly(connection::tryDisconnect));
        closer.setDaemon(true);
        closer.start();
    }

    private void dropTables() {
        for (String table : TABLES) {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS " + table + (postgres() ? " CASCADE" : "")));
        }
    }

    private String idColumn() {
        return postgres() ? "id BIGSERIAL PRIMARY KEY" : "mysql".equals(target) ? "id BIGINT AUTO_INCREMENT PRIMARY KEY"
                : "id INTEGER PRIMARY KEY AUTOINCREMENT";
    }

    private String timeType() {
        return postgres() ? "TIMESTAMP" : "mysql".equals(target) ? "DATETIME" : "TEXT";
    }

    private void check(String text, Callable<String> body) {
        String problem;
        try {
            problem = body.call();
        } catch (Throwable error) {
            String message = error.getClass().getSimpleName() + ": " + error.getMessage();
            int line = message.indexOf('\n');
            problem = "threw " + (line < 0 ? message : message.substring(0, line));
        }
        t.check(problem == null, target + " " + text + (problem == null ? "" : " | " + problem));
        TestKit.quietly(() -> db.getConnection().rollback());
    }

    private Team team(String name) throws Exception {
        Team team = new Team();
        team.setDatabase(db);
        team.name = name;
        team.tryInsert();
        return team;
    }

    private static String describe(Team team) {
        return team == null ? "null" : team.id + "/" + team.name;
    }

    private static String describe(Team[] teams) {
        return teams == null ? "null" : Arrays.toString(Arrays.stream(teams).map(NestedModelTest::describe).toArray());
    }

    private static Tree chain(int depth) {
        Tree root = new Tree();
        root.label = "0";
        Tree current = root;
        for (int i = 1; i < depth; i++) {
            current.child = new Tree();
            current.child.label = String.valueOf(i);
            current = current.child;
        }
        return root;
    }

    private static int depth(Tree tree) {
        int depth = 0;
        for (Tree node = tree; node != null; node = node.child) {
            depth++;
        }
        return depth;
    }

    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    // ------------------------------------------------------------------ foreign keys

    private void foreignKeys() {
        check("a foreign key model is saved as its id and loaded back with its columns", () -> {
            Person person = new Person();
            person.setDatabase(db);
            person.name = "ana";
            person.team = core;
            person.tryInsert();
            String stored = db.tryExecuteAsJson("SELECT team_id FROM nm_people WHERE id = " + person.id).toString();
            Person back = db.query(Person.class).where("id", person.id).tryFirst();
            if (!stored.contains(":" + core.id + "}")) {
                return "stored " + stored;
            }
            return "core".equals(back.team == null ? null : back.team.name) ? null : "read team " + describe(back.team);
        });
        check("foreignInsert inserts a new nested model first and stores its id", () -> {
            Person person = new Person();
            person.setDatabase(db);
            person.name = "insert";
            person.newTeam = new Team();
            person.newTeam.name = "brand new";
            person.tryInsert();
            Person back = db.query(Person.class).where("id", person.id).tryFirst();
            return person.newTeam.id != null && "brand new".equals(back.newTeam == null ? null : back.newTeam.name) ? null
                    : "nested id " + person.newTeam.id + ", read " + describe(back.newTeam);
        });
        check("foreignUpdate saves the changes of a nested model with its owner", () -> {
            Person person = db.query(Person.class).where("name", "insert").tryFirst();
            person.newTeam.name = "renamed";
            person.tryUpdate();
            String name = db.tryExecuteAsJson("SELECT name FROM nm_teams WHERE id = " + person.newTeam.id).get(0)
                    .getAsJsonObject().get("name").getAsString();
            return "renamed".equals(name) ? null : "the team is still " + name;
        });
    }

    // ------------------------------------------------------------------ models stored as JSON

    private void jsonModels() {
        check("a model inside a model inside a model (stored as JSON text) comes back with every level", () -> {
            Person person = new Person();
            person.setDatabase(db);
            person.name = "json";
            person.address = new Address();
            person.address.street = "Rua A, 10 \"fundos\"";
            person.address.city = "Recife";
            person.address.geo = new Geo();
            person.address.geo.lat = -8.05;
            person.address.geo.lng = -34.9;
            Address old = new Address();
            old.city = "Natal";
            person.history = new ArrayList<>(Arrays.asList(old, null));
            person.tryInsert();
            Person back = db.query(Person.class).where("id", person.id).tryFirst();
            String got = back.address == null ? "no address" : back.address.street + "|" + back.address.city + "|"
                    + (back.address.geo == null ? null : back.address.geo.lat + "," + back.address.geo.lng)
                    + "|history " + (back.history == null ? null : back.history.size() + ":"
                    + (back.history.get(0) == null ? null : back.history.get(0).city) + "," + back.history.get(1));
            return ("Rua A, 10 \"fundos\"|Recife|-8.05,-34.9|history 2:Natal,null").equals(got) ? null : "read " + got;
        });
        check("toJson and set(JSON) keep nested models (foreign and JSON) unchanged", () -> {
            Person back = db.query(Person.class).where("name", "json").tryFirst();
            back.team = core;
            JsonObject first = back.toJson();
            Person copy = new Person();
            copy.setDatabase(db);
            copy.set(first);
            copy.id = back.id;
            copy.created = back.created;
            copy.updated = back.updated;
            JsonObject second = copy.toJson();
            return first.equals(second) ? null : "first " + first + " second " + second;
        });
        check("a Serial model stored as JSON (not a foreign key) keeps its id when read back", () -> {
            Snapshot snapshot = new Snapshot();
            snapshot.setDatabase(db);
            snapshot.team = core;
            snapshot.copies = new Team[]{core, docs};
            snapshot.tryInsert();
            Snapshot back = db.query(Snapshot.class).where("id", snapshot.id).tryFirst();
            String got = describe(back.team) + " " + describe(back.copies);
            String expected = describe(core) + " " + describe(new Team[]{core, docs});
            return expected.equals(got) ? null : "read " + got + ", expected " + expected;
        });
    }

    // ------------------------------------------------------------------ set(JSON)

    private void fromJson() {
        check("set(JSON) with {\"id\": n} for a foreign key loads that row", () -> {
            Person person = new Person();
            person.setDatabase(db);
            person.set(json("{\"team_id\":{\"id\":" + docs.id + "}}"));
            return "docs".equals(person.team == null ? null : person.team.name) ? null : "team " + describe(person.team);
        });
        check("set(JSON) with an object without id creates a new, unsaved nested model", () -> {
            Person person = new Person();
            person.setDatabase(db);
            person.set(json("{\"team_id\":{\"name\":\"draft\"}}"));
            return person.team != null && person.team.id == null && "draft".equals(person.team.name) ? null : "team " + describe(person.team);
        });
        check("set(JSON) with a model inside a model (JSON columns) fills every level", () -> {
            Person person = new Person();
            person.set(json("{\"address\":{\"city\":\"Olinda\",\"geo\":{\"lat\":1.5}},\"history\":[{\"city\":\"a\"},{\"city\":\"b\"}]}"));
            String got = person.address.city + " " + person.address.geo.lat + " " + person.history.size() + person.history.get(1).city;
            return "Olinda 1.5 2b".equals(got) ? null : "got " + got;
        });
        check("set(JSON) with values of the wrong shape for nested models leaves them null instead of failing", () -> {
            Person person = new Person();
            person.setDatabase(db);
            person.set(json("{\"team_id\":[1],\"address\":\"text\",\"history\":{\"city\":\"x\"},\"boss_id\":true}"));
            return person.team == null && person.address == null && person.boss == null ? null
                    : "team " + describe(person.team) + " address " + person.address + " boss " + person.boss;
        });
        check("set(JSON) with plain ids loads the rows when foreignOnlyObject = false", () -> {
            Squad squad = new Squad();
            squad.setDatabase(db);
            squad.set(json("{\"picked\":[" + docs.id + ",null," + core.id + "]}"));
            String got = describe(squad.picked);
            return got.equals(describe(new Team[]{docs, null, core})) ? null : "got " + got;
        });
        check("set(JSON) with plain ids for a foreign array does not produce an array of nulls", () -> {
            Squad squad = new Squad();
            squad.setDatabase(db);
            squad.set(json("{\"teams\":[" + core.id + "," + docs.id + "]}"));
            String got = describe(squad.teams);
            return got.contains("null/") || got.equals("[null, null]") ? "got " + got : null;
        });
    }

    // ------------------------------------------------------------------ foreign arrays

    private void foreignArrays() {
        check("a model with an array and a list of foreign key models can be migrated", () -> {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS nm_squads" + (postgres() ? " CASCADE" : "")));
            MaliciousInputTest.warnings(() -> {
                Migration.migrate(db, Squad.class);
                return null;
            });
            return null;
        });
        check("an array and a list of foreign key models are saved as arrays of ids and loaded back", () -> {
            Squad squad = new Squad();
            squad.setDatabase(db);
            squad.name = "squad";
            squad.teams = new Team[]{core, null, docs};
            squad.members = new ArrayList<>(Arrays.asList(docs));
            squad.tryInsert();
            JsonObject row = db.tryExecuteAsJson("SELECT teams, members FROM nm_squads WHERE id = " + squad.id).get(0).getAsJsonObject();
            String stored = row.get("teams").getAsString().replace(" ", "") + " " + row.get("members").getAsString().replace(" ", "");
            if (!stored.equals("[" + core.id + ",null," + docs.id + "] [" + docs.id + "]")) {
                return "stored " + stored;
            }
            Squad back = db.query(Squad.class).where("id", squad.id).tryFirst();
            String got = describe(back.teams) + " " + (back.members == null ? null : back.members.stream().map(NestedModelTest::describe).toList());
            String expected = describe(new Team[]{core, null, docs}) + " [" + describe(docs) + "]";
            return expected.equals(got) ? null : "read " + got;
        });
        check("foreignInsert inserts the new models of an array of references and stores their ids", () -> {
            Team fresh = new Team();
            fresh.name = "fresh one";
            Squad squad = new Squad();
            squad.setDatabase(db);
            squad.name = "fresh";
            squad.fresh = new Team[]{fresh, core};
            squad.tryInsert();
            Squad back = db.query(Squad.class).where("id", squad.id).tryFirst();
            String got = describe(back.fresh);
            return fresh.id != null && got.equals(describe(new Team[]{fresh, core})) ? null : "inserted id " + fresh.id + ", read " + got;
        });
        check("arrays of references written by older versions (whole objects) are still read", () -> {
            Squad squad = db.query(Squad.class).where("name", "squad").tryFirst();
            db.tryExecuteUpdate("UPDATE nm_squads SET teams = ? WHERE id = ?",
                    "[{\"name\":\"old copy\",\"id\":" + docs.id + "},null]", squad.id);
            Squad back = db.query(Squad.class).where("id", squad.id).tryFirst();
            String got = describe(back.teams);
            return got.equals(describe(new Team[]{docs, null})) ? null : "read " + got;
        });
        if ("sqlite".equals(target)) {
            check("migrating removes the foreign key that older versions put on an array column", () -> {
                db.tryExecuteVoid("DROP TABLE IF EXISTS nm_squads");
                db.tryExecuteVoid("CREATE TABLE nm_squads (" + idColumn() + ", name TEXT, teams TEXT REFERENCES nm_teams(id),"
                        + " members TEXT, created TEXT, updated TEXT)");
                MaliciousInputTest.warnings(() -> {
                    Migration.migrate(db, true, true, Squad.class);
                    return null;
                });
                Squad squad = new Squad();
                squad.setDatabase(db);
                squad.name = "after migration";
                squad.teams = new Team[]{core, docs};
                squad.tryInsert();
                Squad back = db.query(Squad.class).where("id", squad.id).tryFirst();
                return describe(back.teams).equals(describe(new Team[]{core, docs})) ? null : "read " + describe(back.teams);
            });
        }
    }

    // ------------------------------------------------------------------ rows that do not exist

    private void missingRows() {
        check("a foreign key to a row that does not exist is kept when the owner is saved again", () -> {
            db.tryExecuteVoid("CREATE TABLE nm_loose (" + idColumn() + ", name TEXT, team_id BIGINT, created " + timeType()
                    + ", updated " + timeType() + ")");
            db.tryExecuteUpdate("INSERT INTO nm_loose (name, team_id) VALUES ('orphan', 999999)");
            Loose loose = db.query(Loose.class).tryFirst();
            String read = loose.team == null ? "null" : "a team with id " + loose.team.id;
            loose.name = "orphan 2";
            loose.tryUpdate();
            String stored = db.tryExecuteAsJson("SELECT team_id FROM nm_loose").toString();
            return stored.contains("999999") ? null : "read " + read + ", and after saving the column holds " + stored;
        });
    }

    // ------------------------------------------------------------------ cycles and chains

    private void cyclesAndChains() {
        check("two rows that reference each other load without overflowing the stack, as one cycle of two objects", () -> {
            db.tryExecuteUpdate("INSERT INTO nm_people (id, name) VALUES (900001, 'A')");
            db.tryExecuteUpdate("INSERT INTO nm_people (id, name, boss_id) VALUES (900002, 'B', 900001)");
            db.tryExecuteUpdate("UPDATE nm_people SET boss_id = 900002 WHERE id = 900001");
            Database own = own();
            try {
                queries.set(0);
                Person a = own.query(Person.class).where("id", 900001).tryFirst();
                int ran = queries.get();
                if (a.boss == null || !"B".equals(a.boss.name)) {
                    return "A.boss is " + (a.boss == null ? null : a.boss.name);
                }
                return a.boss.boss == a ? null : "A.boss.boss is another object (" + ran + " queries to load A)";
            } finally {
                discard(own);
            }
        });
        check("a row that references itself loads without overflowing the stack", () -> {
            db.tryExecuteUpdate("INSERT INTO nm_people (id, name, boss_id) VALUES (900003, 'C', 900003)");
            Database own = own();
            try {
                queries.set(0);
                Person c = own.query(Person.class).where("id", 900003).tryFirst();
                return c.boss == c ? null : "C.boss is " + (c.boss == null ? null : "another object") + " (" + queries.get() + " queries)";
            } finally {
                discard(own);
            }
        });
        for (int length : new int[]{100, 2000}) {
            check("a chain of " + length + " rows (each the boss of the next) loads without overflowing the stack", () -> {
                db.tryExecuteVoid("DELETE FROM nm_people WHERE id >= 1000000");
                db.executeTransaction(tx -> {
                    for (int i = 0; i < length; i++) {
                        tx.tryExecuteUpdate("INSERT INTO nm_people (id, name, boss_id) VALUES (?, ?, ?)", 1_000_000 + i, "level " + i,
                                i == 0 ? null : (Object) (long) (1_000_000 + i - 1));
                    }
                });
                Database own = own();
                try {
                    Person last = own.query(Person.class).where("id", 1_000_000 + length - 1).tryFirst();
                    int loaded = 0;
                    for (Person p = last; p != null && loaded <= length; p = p.boss) {
                        loaded++;
                    }
                    return loaded == length ? null : "loaded " + loaded + " levels";
                } finally {
                    discard(own);
                }
            });
        }
    }

    // ------------------------------------------------------------------ hooks

    /** Whether {@code afterSelect} listeners see the references already loaded. */
    private void hooks() {
        check("afterSelect listeners run once the references of the rows are loaded", () -> {
            List<String> seen = new ArrayList<>();
            github.alexozk.database.model.ModelListenerAdapter<Person> listener = new github.alexozk.database.model.ModelListenerAdapter<Person>() {
                @Override
                public void afterSelect(Person person) {
                    seen.add(person.team == null ? "no team" : person.team.name);
                }
            };
            Model.addListener(Person.class, listener);
            try {
                db.query(Person.class).where("name", "ana").tryGet();
            } finally {
                Model.removeListener(Person.class, listener);
            }
            return seen.equals(java.util.Collections.singletonList("core")) ? null : "listeners saw " + seen;
        });
    }

    // ------------------------------------------------------------------ number of queries

    private void queryCount() {
        check("a list of 300 rows that share 2 teams loads each team once, not once per row", () -> {
            db.tryExecuteVoid("DELETE FROM nm_people");
            db.executeTransaction(tx -> {
                for (int i = 0; i < 300; i++) {
                    tx.tryExecuteUpdate("INSERT INTO nm_people (name, team_id) VALUES (?, ?)", "row " + i, i % 2 == 0 ? core.id : docs.id);
                }
            });
            queries.set(0);
            ModelList<Person> people = db.query(Person.class).tryGet();
            int ran = queries.get();
            if (people.size() != 300 || people.get(1).team == null) {
                return "read " + people.size() + " rows";
            }
            return ran <= 3 ? null : ran + " queries";
        });
        check("toJson of 1000 rows with a nested team takes under 2 s", () -> {
            db.tryExecuteVoid("DELETE FROM nm_people");
            db.executeTransaction(tx -> {
                for (int i = 0; i < 1000; i++) {
                    tx.tryExecuteUpdate("INSERT INTO nm_people (name, team_id) VALUES (?, ?)", "row " + i, core.id);
                }
            });
            ModelList<Person> people = db.query(Person.class).tryGet();
            long start = System.nanoTime();
            int size = people.toJson().size();
            long ms = (System.nanoTime() - start) / 1_000_000;
            return size == 1000 && ms < 2000 ? null : size + " objects in " + ms + " ms";
        });
    }

    // ------------------------------------------------------------------ deep JSON models

    private void deepJsonModels() {
        for (int depth : new int[]{100, 200, github.alexozk.database.model.cast.CastUtil.MAX_MODEL_DEPTH}) {
            check("a model nested " + depth + " levels deep (stored as JSON) is saved and read back with every level", () -> {
                Holder holder = new Holder();
                holder.setDatabase(db);
                holder.tree = chain(depth);
                holder.tryInsert();
                Holder back = db.query(Holder.class).where("id", holder.id).tryFirst();
                int read = depth(back.tree);
                return read == depth ? null : "read " + read + " levels";
            });
        }
        check("a model nested deeper than the limit is refused with IllegalArgumentException and nothing is saved", () -> {
            long before = db.tryExecuteAsJson("SELECT COUNT(*) AS c FROM nm_holders").get(0).getAsJsonObject().get("c").getAsLong();
            Holder holder = new Holder();
            holder.setDatabase(db);
            holder.tree = chain(github.alexozk.database.model.cast.CastUtil.MAX_MODEL_DEPTH + 1);
            try {
                holder.tryInsert();
                return "saved";
            } catch (IllegalArgumentException refused) {
                long after = db.tryExecuteAsJson("SELECT COUNT(*) AS c FROM nm_holders").get(0).getAsJsonObject().get("c").getAsLong();
                return after == before ? null : "a row was written";
            }
        });
        check("toJson of a model nested 5000 levels deep throws IllegalArgumentException instead of overflowing the stack", () -> {
            try {
                chain(5000).toJson();
                return "no exception";
            } catch (IllegalArgumentException refused) {
                return null;
            }
        });
    }

    // ------------------------------------------------------------------ join = true

    private void joins() {
        check("a model with join = true can be inserted, updated and deleted", () -> {
            MaliciousInputTest.warnings(() -> {
                Migration.migrate(db, Joined.class);
                return null;
            });
            Joined joined = new Joined();
            joined.setDatabase(db);
            joined.name = "joined";
            joined.team = core;
            joined.tryInsert();
            joined.name = "joined 2";
            joined.tryUpdate();
            Joined back = db.query(Joined.class).where("id", joined.id).tryFirst();
            String name = back == null ? null : back.name;
            joined.tryDelete();
            return "joined 2".equals(name) ? null : "read " + name;
        });
    }

    // ------------------------------------------------------------------ casts

    private static String text(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Tree) {
            return "Tree(" + ((Tree) value).label + "," + text(((Tree) value).child) + ")";
        }
        if (value.getClass().isArray()) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < Array.getLength(value); i++) {
                sb.append(i == 0 ? "" : ",").append(text(Array.get(value, i)));
            }
            return sb.append("]").toString();
        }
        if (value instanceof java.util.Date) {
            return value.getClass().getSimpleName() + ":" + ((java.util.Date) value).getTime();
        }
        return String.valueOf(value);
    }

    private static List<String> differences(Object written, Object read, boolean onlyFillable) throws IllegalAccessException {
        List<String> differences = new ArrayList<>();
        for (Field field : written.getClass().getFields()) {
            Column column = field.getAnnotation(Column.class);
            if (column == null || field.getName().equals("created") || field.getName().equals("updated")
                    || (onlyFillable && !column.fill())) {
                continue;
            }
            String a = text(field.get(written));
            String b = text(field.get(read));
            if (!a.equals(b)) {
                differences.add(field.getName() + ": wrote " + a + " read " + b);
            }
        }
        return differences;
    }

    private void casts() {
        check("arrays and lists of every supported type, with null elements, are saved and read back unchanged", () -> {
            Casts casts = new Casts();
            casts.setDatabase(db);
            casts.ints = new int[]{1, -2, Integer.MAX_VALUE};
            casts.longs = new long[]{Long.MIN_VALUE, 0};
            casts.doubles = new double[]{1.5, -0.25, 1e300};
            casts.bools = new boolean[]{true, false};
            casts.chars = new char[]{'a', 'ç', '"'};
            casts.shorts = new short[]{-32768, 7};
            casts.floats = new float[]{1.25f};
            casts.boxed = new Integer[]{1, null, 3};
            casts.strings = new String[]{"a", null, "", "x\"y,z]"};
            casts.colors = new Color[]{Color.GREEN, null};
            casts.dates = new java.util.Date[]{new java.util.Date(1_700_000_000_123L), null};
            casts.stamps = new java.sql.Timestamp[]{new java.sql.Timestamp(1_700_000_000_456L)};
            casts.days = new java.sql.Date[]{java.sql.Date.valueOf("2024-02-29")};
            casts.times = new java.sql.Time[]{java.sql.Time.valueOf("23:59:58")};
            casts.longList = new ArrayList<>(Arrays.asList(5L, null));
            casts.boolList = new ArrayList<>(Arrays.asList(true, null, false));
            casts.colorList = new ArrayList<>(Arrays.asList(Color.RED));
            JsonObject object = new JsonObject();
            object.addProperty("k", 1);
            casts.jsonList = new ArrayList<>(Arrays.asList(object, null));
            casts.objects = new JsonObject[]{object};
            casts.array = JsonParser.parseString("[1,\"two\",{\"three\":3},null]").getAsJsonArray();
            casts.letter = 'Z';
            casts.primInt = 42;
            casts.primBool = true;
            casts.primDouble = 2.5;
            casts.primChar = 'q';
            casts.trees = new Tree[]{chain(2), null};
            casts.tryInsert();
            Casts back = db.query(Casts.class).where("id", casts.id).tryFirst();
            List<String> differences = differences(casts, back, false);
            if (!differences.isEmpty()) {
                return String.join(" ; ", differences);
            }
            Casts copy = new Casts();
            copy.set(back.toJson());
            differences = differences(back, copy, true);
            return differences.isEmpty() ? null : "toJson/set changed " + String.join(" ; ", differences);
        });
        check("empty arrays and lists stay empty", () -> {
            Casts casts = new Casts();
            casts.setDatabase(db);
            casts.ints = new int[0];
            casts.strings = new String[0];
            casts.longList = new ArrayList<>();
            casts.trees = new Tree[0];
            casts.primChar = 'x';
            casts.tryInsert();
            Casts back = db.query(Casts.class).where("id", casts.id).tryFirst();
            String got = text(back.ints) + " " + text(back.strings) + " " + back.longList + " " + text(back.trees);
            return "[] [] [] []".equals(got) ? null : "read " + got;
        });
        check("a model with a char field that was never set can be saved", () -> {
            Casts casts = new Casts();
            casts.setDatabase(db);
            casts.tryInsert();
            return casts.id == null ? "not saved" : null;
        });
    }

    // ------------------------------------------------------------------ threads

    private void threads() {
        check("8 threads reading rows with nested teams through one SynchronizedDatabase all see the right teams", () -> {
            SynchronizedDatabase shared = new SynchronizedDatabase(db);
            ExecutorService pool = Executors.newFixedThreadPool(8);
            List<Future<String>> results = new ArrayList<>();
            try {
                for (int i = 0; i < 8; i++) {
                    results.add(pool.submit(() -> {
                        for (int round = 0; round < 20; round++) {
                            ModelList<Person> people = shared.query(Person.class).limit(50).tryGet();
                            for (Person person : people) {
                                if (person.team == null || !"core".equals(person.team.name)) {
                                    return "row " + person.id + " has team " + describe(person.team);
                                }
                            }
                        }
                        return null;
                    }));
                }
                for (Future<String> result : results) {
                    String problem = result.get(120, TimeUnit.SECONDS);
                    if (problem != null) {
                        return problem;
                    }
                }
            } finally {
                pool.shutdownNow();
            }
            return null;
        });
    }
}
