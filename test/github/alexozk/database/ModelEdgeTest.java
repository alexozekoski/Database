package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelListenerAdapter;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.ModelUtil;
import github.alexozk.database.model.Table;
import github.alexozk.database.migration.SeederUtil;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Model features that the other suites do not reach: {@code Byte} fields, numbers read
 * from text columns or JSON strings, list fields in JSON filters, hash collections, the listener adapter,
 * {@link ModelList} helpers and the non-throwing methods when the database refuses the statement.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL.</p>
 */
public final class ModelEdgeTest {

    @Table("me_files")
    public static class FileRow extends ModelSerial<FileRow> {

        @Column("name") public String name;
        @Column("small") public Byte small;
        @Column(value = "tags", listType = String.class) public List<String> tags;
        @Column("codes") public String[] codes;
    }

    /** Numbers and booleans mapped to columns created as TEXT by hand. */
    @Table("me_text")
    public static class TextNumbers extends ModelSerial<TextNumbers> {

        @Column("l") public Long l;
        @Column("i") public Integer i;
        @Column("sh") public Short sh;
        @Column("d") public Double d;
        @Column("f") public Float f;
        @Column("b") public Boolean b;
        @Column("bt") public Byte by;
    }

    @Table("me_people")
    public static class Person extends ModelSerial<Person> {

        @Column(value = "name", notnull = true) public String name;
        @Column("city") public String city;
        @Column("age") public Integer age;

        public Person() {
        }

        public Person(Database database) {
            super(database);
        }
    }

    @Table("me_teams")
    public static class MeTeam extends ModelSerial<MeTeam> {

        @Column("name") public String name;
    }

    /** Stored as JSON text in its column. */
    public static class Profile extends Model<Profile> {

        @Column("bio") public String bio;
        @Column("level") public Integer level;
    }

    @Table("me_members")
    public static class Member extends ModelSerial<Member> {

        @Column("name") public String name;
        @Column(value = "team_id", foreignKey = MeTeam.class, foreignOnlyObject = false, foreignInsert = true,
                foreignUpdate = true) public MeTeam team;
        @Column(value = "strict_team_id", foreignKey = MeTeam.class) public MeTeam strictTeam;
        @Column(value = "profile", text = true) public Profile profile;
        @Column("born") public java.sql.Date born;
        @Column("seen") public java.sql.Timestamp seen;
        @Column("starts") public java.sql.Time starts;
        @Column("happened") public java.util.Date happened;
    }

    /** Binary data in every accepted form. */
    @Table("me_bytes")
    public static class Bytes extends ModelSerial<Bytes> {

        @Column("raw") public byte[] raw;
        @Column("boxed") public Byte[] boxed;
        @Column(value = "listed", listType = Byte.class) public List<Byte> listed;
    }

    /** Not supported: binary data is declared as byte[]. */
    @Table("me_blobs")
    public static class BlobRow extends ModelSerial<BlobRow> {

        @Column("data") public java.sql.Blob data;
    }

    /** Has no usable constructor: {@link Model#newInstance(Class)} must return {@code null}. */
    @Table("me_people")
    public abstract static class AbstractPerson extends ModelSerial<AbstractPerson> {
    }

    private final TestKit t;
    private final Database db;
    private final String target;

    private ModelEdgeTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("ModelEdgeTest " + target);
        Database db = TestKit.open(args);
        ModelEdgeTest test = new ModelEdgeTest(t, db, target);
        try {
            test.cleanup();
            Migration.migrate(db, FileRow.class, Person.class, MeTeam.class, Member.class, Bytes.class);
            db.tryExecuteVoid("CREATE TABLE me_text (id INTEGER PRIMARY KEY, l TEXT, i TEXT, sh TEXT, d TEXT, f TEXT, "
                    + "b TEXT, bt TEXT, created TIMESTAMP, updated TIMESTAMP)");
            test.byteFields();
            test.binaryArrays();
            test.booleansFromText();
            test.blobFieldsAreRefused();
            test.columnFlagsJson();
            test.numbersFromText();
            test.numbersFromJsonStrings();
            test.listFieldsInQueries();
            test.hashCollections();
            test.modelHelpers();
            test.listHelpers();
            test.listenerAdapter();
            test.failuresWithoutExceptions();
            test.datesFromJson();
            test.foreignModelsFromJson();
            test.nestedJsonColumn();
            test.seederFailures();
        } finally {
            test.cleanup();
            db.tryDisconnect();
        }
        t.done();
    }

    private void cleanup() {
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS me_text"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS me_files"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS me_people"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS me_members"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS me_teams"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS me_bytes"));
        TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS me_blobs"));
    }

    private String l(String text) {
        return target + " " + text;
    }

    private Person person(String name, String city, Integer age) throws Exception {
        Person person = new Person(db);
        person.name = name;
        person.city = city;
        person.age = age;
        person.tryInsert();
        return person;
    }

    // ------------------------------------------------------------------ Byte

    private void byteFields() throws Exception {
        FileRow row = new FileRow();
        row.setDatabase(db);
        row.name = "a.bin";
        row.small = (byte) -7;
        t.succeeds(row::tryInsert, l("insert a model with a Byte field"));

        FileRow read = db.query(FileRow.class).where("id", row.getId()).tryGet().get(0);
        t.equal(read.small, (byte) -7, l("Byte field round trip"));

        JsonObject json = row.toJson();
        t.equal(json.get("small").getAsInt(), -7, l("Byte is exported as a number"));

        FileRow fromJson = new FileRow();
        fromJson.set(JsonParser.parseString("{\"small\":12}").getAsJsonObject());
        t.equal(fromJson.small, (byte) 12, l("Byte is read from JSON"));
        fromJson.set(JsonParser.parseString("{\"small\":null}").getAsJsonObject());
        t.check(fromJson.small == null, l("JSON null clears a Byte"));
        fromJson.set(JsonParser.parseString("{\"small\":300}").getAsJsonObject());
        t.check(fromJson.small == null, l("A number outside the byte range becomes null instead of wrapping"));

        TextNumbers exact = new TextNumbers();
        exact.set(JsonParser.parseString("{\"i\":3000000000,\"sh\":40000,\"l\":1e30}").getAsJsonObject());
        t.check(exact.i == null && exact.sh == null && exact.l == null,
                l("Integer, Short and Long outside their range become null instead of wrapping"));
        exact.set(JsonParser.parseString("{\"i\":1.5,\"l\":2.0,\"sh\":\"3\"}").getAsJsonObject());
        t.check(exact.i == null && Long.valueOf(2).equals(exact.l) && Short.valueOf((short) 3).equals(exact.sh),
                l("a fraction is refused for integer fields, 2.0 is accepted"));
    }

    // ------------------------------------------------------------------ byte[], Byte[] and List<Byte>

    private void binaryArrays() throws Exception {
        byte[] bytes = {0, 1, (byte) 0x7f, (byte) 0x80, (byte) 0xff};
        Bytes row = new Bytes();
        row.setDatabase(db);
        row.raw = bytes.clone();
        row.boxed = new Byte[]{0, 1, 127, -128, -1};
        row.listed = new ArrayList<>(Arrays.asList((byte) 0, (byte) 1, (byte) 127, (byte) -128, (byte) -1));
        row.tryInsert();
        Bytes read = db.query(Bytes.class).where("id", row.getId()).tryGet().get(0);
        t.equal(read.raw, bytes, l("byte[] round trip"));
        t.equal(read.boxed, new Byte[]{0, 1, 127, -128, -1}, l("Byte[] round trip"));
        t.equal(read.listed, Arrays.asList((byte) 0, (byte) 1, (byte) 127, (byte) -128, (byte) -1), l("List<Byte> round trip"));

        JsonObject json = row.toJson();
        t.check("AAF/gP8=".equals(json.get("raw").getAsString()) && "AAF/gP8=".equals(json.get("boxed").getAsString())
                && "AAF/gP8=".equals(json.get("listed").getAsString()), l("byte[], Byte[] and List<Byte> are exported as Base64"));
        Bytes fromBase64 = new Bytes();
        fromBase64.set(JsonParser.parseString("{\"raw\":\"AAF/gP8=\",\"boxed\":\"AAF/gP8=\",\"listed\":\"AAF/gP8=\"}")
                .getAsJsonObject());
        t.check(Arrays.equals(fromBase64.raw, bytes) && Arrays.equals(fromBase64.boxed, read.boxed)
                && read.listed.equals(fromBase64.listed), l("byte[], Byte[] and List<Byte> are read from Base64"));
        Bytes fromNumbers = new Bytes();
        fromNumbers.set(JsonParser.parseString("{\"raw\":[1,2],\"boxed\":[3,4],\"listed\":[5,6]}").getAsJsonObject());
        t.check(Arrays.equals(fromNumbers.raw, new byte[]{1, 2}) && Arrays.equals(fromNumbers.boxed, new Byte[]{3, 4})
                && Arrays.asList((byte) 5, (byte) 6).equals(fromNumbers.listed), l("binary fields are read from JSON arrays of numbers"));

        Bytes empty = new Bytes();
        empty.setDatabase(db);
        empty.raw = new byte[0];
        empty.boxed = new Byte[0];
        empty.listed = new ArrayList<>();
        empty.tryInsert();
        Bytes readEmpty = db.query(Bytes.class).where("id", empty.getId()).tryGet().get(0);
        t.check(readEmpty.raw != null && readEmpty.raw.length == 0 && readEmpty.boxed != null && readEmpty.boxed.length == 0,
                l("empty binary data stays empty, not null"));

        Bytes withNull = new Bytes();
        withNull.setDatabase(db);
        withNull.boxed = new Byte[]{1, null};
        t.rejects(Exception.class, withNull::tryInsert, l("a Byte[] with a null element is refused instead of losing data"));
        t.equal(db.query(Bytes.class).tryCount(), 2L, l("the refused row was not stored"));
    }

    // ------------------------------------------------------------------ booleans

    private void booleansFromText() throws Exception {
        String[][] texts = {{"t", "true"}, {"1", "true"}, {"YES", "true"}, {"on", "true"}, {"f", "false"}, {"0", "false"},
            {"no", "false"}, {"Off", "false"}, {"maybe", "null"}};
        int id = 100;
        for (String[] item : texts) {
            db.tryExecuteUpdate("INSERT INTO me_text (id, b) VALUES (?, ?)", id, item[0]);
            TextNumbers row = db.query(TextNumbers.class).where("id", id).tryGet().get(0);
            t.equal(String.valueOf(row.b), item[1], l("Boolean read from text '" + item[0] + "'"));
            id++;
        }
        Object[][] json = {{"1", Boolean.TRUE}, {"0", Boolean.FALSE}, {"true", Boolean.TRUE}, {"\"t\"", Boolean.TRUE},
            {"\"off\"", Boolean.FALSE}, {"\"maybe\"", null}, {"2", null}};
        for (Object[] item : json) {
            TextNumbers row = new TextNumbers();
            row.set(JsonParser.parseString("{\"b\":" + item[0] + "}").getAsJsonObject());
            t.equal(row.b, item[1], l("Boolean read from JSON " + item[0]));
        }
    }

    // ------------------------------------------------------------------ Blob fields

    private void blobFieldsAreRefused() throws Exception {
        t.rejects(IllegalArgumentException.class, () -> Migration.migrate(db, BlobRow.class),
                l("migrating a model with a java.sql.Blob field is refused"));
        t.check(!db.hasTable("me_blobs"), l("the refused table is not created"));
        try {
            Migration.migrate(db, BlobRow.class);
        } catch (IllegalArgumentException refused) {
            t.check(refused.getMessage().contains("byte[]") && refused.getMessage().contains("BlobRow.data"),
                    l("the message names the field and points to byte[]") + " | " + refused.getMessage());
        }
        BlobRow row = new BlobRow();
        row.setDatabase(db);
        t.rejects(IllegalArgumentException.class, row::tryInsert, l("insert of a Blob model is refused"));
        t.rejects(IllegalArgumentException.class, () -> db.query(BlobRow.class), l("querying a Blob model is refused"));
        t.rejects(IllegalArgumentException.class, row::toJson, l("toJson of a Blob model is refused"));
    }

    // ------------------------------------------------------------------ ModelUtil.toJson(Column)

    private void columnFlagsJson() throws Exception {
        Column column = Person.class.getField("name").getAnnotation(Column.class);
        JsonObject flags = ModelUtil.toJson(column);
        t.equal(new java.util.TreeSet<>(flags.keySet()).toString(), "[fill, insert, notnull, string, text, update]",
                l("ModelUtil.toJson(Column) has each flag once"));
        t.check(flags.get("notnull").getAsBoolean() && flags.get("string").getAsInt() == -1,
                l("ModelUtil.toJson(Column) values"));
    }

    // ------------------------------------------------------------------ text columns

    private void numbersFromText() throws Exception {
        db.tryExecuteUpdate("INSERT INTO me_text (id, l, i, sh, d, f, b, bt) VALUES (1, '9007199254740993', '-42', "
                + "'7', '2.5', '1.25', 'true', '5')");
        TextNumbers row = db.query(TextNumbers.class).where("id", 1).tryGet().get(0);
        t.equal(row.l, 9007199254740993L, l("Long read from a TEXT column"));
        t.equal(row.i, -42, l("Integer read from a TEXT column"));
        t.equal(row.sh, (short) 7, l("Short read from a TEXT column"));
        t.equal(row.d, 2.5, l("Double read from a TEXT column"));
        t.equal(row.f, 1.25f, l("Float read from a TEXT column"));
        t.equal(row.b, true, l("Boolean read from a TEXT column"));
        t.equal(row.by, (byte) 5, l("Byte read from a TEXT column"));
    }

    private void numbersFromJsonStrings() {
        TextNumbers row = new TextNumbers();
        row.set(JsonParser.parseString("{\"l\":\"12\",\"i\":\"-3\",\"sh\":\"4\",\"d\":\"0.5\",\"f\":\"2\",\"b\":\"true\","
                + "\"bt\":\"9\"}").getAsJsonObject());
        t.check(Long.valueOf(12).equals(row.l) && Integer.valueOf(-3).equals(row.i) && Short.valueOf((short) 4).equals(row.sh)
                && Double.valueOf(0.5).equals(row.d) && Float.valueOf(2).equals(row.f) && Boolean.TRUE.equals(row.b)
                && Byte.valueOf((byte) 9).equals(row.by), l("numbers and booleans are read from JSON strings"));
        row.set(JsonParser.parseString("{\"l\":\"x\",\"i\":\"1.5.2\",\"sh\":\"big\",\"d\":\"none\",\"f\":\"?\",\"bt\":\"b\"}")
                .getAsJsonObject());
        t.check(row.l == null && row.i == null && row.sh == null && row.d == null && row.f == null && row.by == null,
                l("invalid JSON numbers become null"));
    }

    // ------------------------------------------------------------------ list fields

    private void listFieldsInQueries() throws Exception {
        Field tags = FileRow.class.getField("tags");
        Field codes = FileRow.class.getField("codes");
        JsonArray values = JsonParser.parseString("[\"red\",\"blue\"]").getAsJsonArray();
        Object fromArray = ModelUtil.getQuery(new FileRow(), new ArrayList<>(), codes, values, false);
        Object fromList = ModelUtil.getQuery(new FileRow(), new ArrayList<>(), tags, values, false);
        t.check(fromArray != null, l("getQuery converts a JSON array for a String[] field"));
        t.equal(fromList, fromArray, l("getQuery converts a JSON array for a List<String> field the same way"));

        FileRow row = new FileRow();
        row.setDatabase(db);
        row.name = "tagged";
        row.tags = new ArrayList<>(Arrays.asList("red", "blue"));
        row.codes = new String[]{"red", "blue"};
        row.tryInsert();
        JsonObject filter = JsonParser.parseString("{\"where\":{\"tags\":[\"red\",\"blue\"]}}").getAsJsonObject();
        ModelList<FileRow> found = db.query(FileRow.class).query(filter).tryGet();
        t.equal(found.size(), 1, l("JSON filter on a List field finds the row with the same list"));
    }

    // ------------------------------------------------------------------ hash collections

    private void hashCollections() throws Exception {
        Person ana = new Person(db);
        ana.name = "Ana";
        Set<Person> set = new HashSet<>();
        set.add(ana);
        ana.city = "Recife";
        ana.age = 30;
        t.check(set.contains(ana), l("a model stays in a HashSet after its fields change"));
        t.check(set.remove(ana), l("a model can be removed from a HashSet after its fields change"));
        Person other = new Person(db);
        other.name = "Ana";
        t.check(!ana.equals(other), l("two unsaved models are not equal"));
        Set<Person> fresh = new HashSet<>(Arrays.asList(ana, other));
        t.equal(fresh.size(), 2, l("a HashSet keeps every unsaved model"));
        ana.tryInsert();
        t.check(fresh.contains(ana), l("a model stays in a HashSet after insert assigns its id"));
        Person reloaded = db.query(Person.class).where("id", ana.getId()).tryGet().get(0);
        t.check(reloaded.equals(ana) && ana.equals(reloaded), l("two instances of the same saved row are equal"));
        t.equal(reloaded.hashCode(), ana.hashCode(), l("equal models have the same hashCode"));
        t.check(fresh.contains(reloaded), l("a reloaded instance is found in a set holding the original"));
        t.check(!ana.equals(null) && !ana.equals("Ana"), l("equals(null) and other types are false"));
        reloaded.delete();
    }

    // ------------------------------------------------------------------ Model helpers

    private void modelHelpers() throws Exception {
        person("Ana", "Recife", 30);
        person("Bia", "Recife", 25);
        Person carla = person("Carla", "Natal", 41);
        Person probe = new Person(db);
        t.equal(probe.countDistinct("city"), 2L, l("Model.countDistinct"));
        t.equal(db.query(Person.class).countDistinct("city"), 2L, l("QueryModel.countDistinct"));
        t.equal(JsonParser.parseString(carla.toString()).getAsJsonObject().get("name").getAsString(), "Carla",
                l("toString is the model JSON"));

        Person copy = new Person(db);
        copy.copy(carla);
        t.check("Carla".equals(copy.name) && Integer.valueOf(41).equals(copy.age) && carla.getId().equals(copy.getId()),
                l("copy() copies every column"));

        t.check(Model.newInstance(AbstractPerson.class) == null, l("newInstance returns null for an abstract model"));
        t.rejects(Exception.class, () -> Model.tryNewInstance(AbstractPerson.class, db),
                l("tryNewInstance throws for an abstract model"));
        Person viaDatabase = Model.newInstance(Person.class, db);
        t.check(viaDatabase != null && viaDatabase.getDatabase() == db, l("newInstance(class, db) uses the (Database) constructor"));

        long next = probe.getNextSequecialId();
        t.check(next > carla.getId(), l("getNextSequecialId is after the last id"));
        Person manual = new Person(db);
        manual.setId(next + 10);
        manual.name = "Manual";
        manual.tryInsert();
        t.equal(db.query(Person.class).where("id", manual.getId()).where("name", "Manual").tryCount(), 1L,
                l("id is a serial column: insert stores the generated id in the model, even after setId"));
        t.check(probe.getNextSequecialId() > manual.getId(), l("getNextSequecialId follows the last insert"));
        t.check(!probe.isDebugger() && probe.setDebugger(true).isDebugger(), l("debugger flag of a model"));
        probe.setDebugger(false);
    }

    // ------------------------------------------------------------------ ModelList helpers

    private void listHelpers() throws Exception {
        ModelList<Person> people = db.query(Person.class).where("city", "Recife").orderByAsc("name").tryGet();
        t.equal(Arrays.asList(people.getColumn(String.class, "name")), Arrays.asList("Ana", "Bia"), l("ModelList.getColumn"));
        t.equal(people.getColumnAsList(Integer.class, "age"), Arrays.asList(30, 25), l("ModelList.getColumnAsList"));
        t.equal(people.toJson("name").toString(), "[{\"name\":\"Ana\"},{\"name\":\"Bia\"}]", l("ModelList.toJson(columns)"));
        t.check(people.getColumn(String.class, "missing") == null && people.getColumnAsList(String.class, "missing") == null,
                l("getColumn and getColumnAsList return null for an unknown column"));

        ModelList<Person> imported = new ModelList<>(Person.class);
        imported.set(JsonParser.parseString("[{\"name\":\"X\",\"age\":1},{\"name\":\"Y\",\"age\":2}]").getAsJsonArray(), false);
        t.equal(imported.size(), 2, l("ModelList.set(JsonArray, force) adds one model per object"));
        t.equal(imported.get(1).age, 2, l("ModelList.set fills the models"));
    }

    // ------------------------------------------------------------------ listener adapter

    private void listenerAdapter() throws Exception {
        int[] inserted = new int[1];
        ModelListenerAdapter<Person> listener = new ModelListenerAdapter<Person>() {
            @Override
            public void afterInsert(Person model) {
                inserted[0]++;
            }
        };
        Model.addListener(Person.class, listener);
        try {
            Person dora = person("Dora", "Natal", 50);
            dora.age = 51;
            t.check(dora.update(), l("update works with a listener that keeps the adapter defaults"));
            t.check(dora.refresh(), l("refresh works with the adapter defaults"));
            t.check(dora.delete(), l("delete works with the adapter defaults"));
            t.equal(inserted[0], 1, l("only the overridden hook runs"));
        } finally {
            Model.removeListener(Person.class, listener);
        }
        ModelListenerAdapter<Person> plain = new ModelListenerAdapter<>();
        t.succeeds(() -> {
            Person p = new Person(db);
            plain.onInsert(p);
            plain.afterInsert(p);
            plain.onUpdate(p, null);
            plain.afterUpdate(p, null);
            plain.onDelete(p);
            plain.afterDelete(p);
            plain.onSelect(p);
            plain.afterSelect(p);
            plain.onRefresh(p, null);
            plain.afterRefresh(p, null);
            plain.getErrors(p, new JsonObject(), "insert");
        }, l("every adapter hook is a no-op"));
    }

    // ------------------------------------------------------------------ non-throwing API

    private void failuresWithoutExceptions() throws Exception {
        Person eva = person("Eva", "Natal", 22);
        Person missing = new Person(db);
        missing.name = null; // NOT NULL
        t.check(!missing.insert(), l("insert() returns false when the database refuses the row"));
        db.tryExecuteVoid("DROP TABLE me_people");
        try {
            eva.age = 23;
            t.check(!eva.update(), l("update() returns false when the table is gone"));
            t.check(!eva.refresh(), l("refresh() returns false when the table is gone"));
            t.check(!eva.delete(), l("delete() returns false when the table is gone"));
            t.check(db.query(Person.class).get() == null, l("QueryModel.get() returns null when the table is gone"));
            t.equal(db.query(Person.class).count(), -1L, l("count() returns -1 when the table is gone"));
            t.equal(db.query(Person.class).countDistinct("city"), -1L, l("countDistinct() returns -1 when the table is gone"));
        } finally {
            Migration.migrate(db, Person.class);
        }
        t.equal(db.query(Person.class).tryCount(), 0L, l("connection usable after the failures"));
    }

    // ------------------------------------------------------------------ dates from JSON

    private void datesFromJson() {
        Member m = new Member();
        m.set(JsonParser.parseString("{\"born\":\"2024-02-29\",\"seen\":\"2024-02-29T10:15:30\",\"starts\":\"10:15\","
                + "\"happened\":\"2024-02-29 10:15:30\"}").getAsJsonObject());
        t.check(m.born != null && m.born.toString().equals("2024-02-29"), l("Date from yyyy-MM-dd"));
        t.check(m.seen != null && m.seen.toString().startsWith("2024-02-29 10:15:30"), l("Timestamp from ISO text"));
        t.check(m.starts != null && m.starts.toString().equals("10:15:00"), l("Time from HH:mm"));
        t.check(m.happened != null && new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(m.happened)
                .equals("2024-02-29 10:15:30"), l("java.util.Date from yyyy-MM-dd HH:mm:ss"));
        m.set(JsonParser.parseString("{\"seen\":0,\"born\":86400000,\"starts\":\"23:59:59\"}").getAsJsonObject());
        t.check(m.seen != null && m.seen.getTime() == 0L && m.born != null && m.born.getTime() == 86400000L
                && m.starts.toString().equals("23:59:59"), l("dates from epoch milliseconds and HH:mm:ss"));
        m.set(JsonParser.parseString("{\"happened\":\"02/13/2024\"}").getAsJsonObject());
        t.check(m.happened != null && new java.text.SimpleDateFormat("yyyy-MM-dd").format(m.happened).equals("2024-02-13"),
                l("02/13/2024 is read as MM/dd/yyyy (13 is not a month) instead of rolling over to 2025"));
        String[] invalid = {"2024-02-30", "2023-02-29", "2024-13-01", "not a date", "2024-02-29 garbage"};
        for (String text : invalid) {
            Member bad = new Member();
            t.succeeds(() -> bad.set(JsonParser.parseString("{\"born\":\"" + text + "\",\"seen\":\"" + text
                    + "\",\"happened\":\"" + text + "\"}").getAsJsonObject()), l("set() with invalid date \"" + text + "\" does not throw"));
            t.check(bad.born == null && bad.seen == null && bad.happened == null, l("invalid date \"" + text + "\" becomes null"));
        }
        for (String text : new String[]{"25:00", "10:61", "24:00:01", "noon"}) {
            Member bad = new Member();
            t.succeeds(() -> bad.set(JsonParser.parseString("{\"starts\":\"" + text + "\"}").getAsJsonObject()),
                    l("set() with invalid time \"" + text + "\" does not throw"));
            t.check(bad.starts == null, l("invalid time \"" + text + "\" becomes null"));
        }
    }

    // ------------------------------------------------------------------ foreign models from JSON

    private void foreignModelsFromJson() throws Exception {
        MeTeam core = new MeTeam();
        core.setDatabase(db);
        core.name = "core";
        core.tryInsert();

        Member byId = new Member();
        byId.setDatabase(db);
        byId.set(JsonParser.parseString("{\"team_id\":" + core.getId() + ",\"strict_team_id\":" + core.getId() + "}")
                .getAsJsonObject());
        t.check(byId.team != null && "core".equals(byId.team.name), l("a foreign id in JSON loads the related model"));
        t.check(byId.strictTeam == null, l("foreignOnlyObject (the default) ignores a bare id"));

        Member byObject = new Member();
        byObject.setDatabase(db);
        byObject.set(JsonParser.parseString("{\"team_id\":{\"id\":" + core.getId() + "}}").getAsJsonObject());
        t.check(byObject.team != null && "core".equals(byObject.team.name), l("{\"id\": n} loads the related model"));

        Member newTeam = new Member();
        newTeam.setDatabase(db);
        newTeam.name = "eve";
        newTeam.set(JsonParser.parseString("{\"team_id\":{\"name\":\"ops\"}}").getAsJsonObject());
        t.check(newTeam.team != null && newTeam.team.getId() == null && "ops".equals(newTeam.team.name),
                l("an object without id creates a new related model"));
        newTeam.tryInsert();
        t.check(newTeam.team.getId() != null && db.query(MeTeam.class).where("name", "ops").tryCount() == 1L,
                l("foreignInsert saves the new related model before the owner"));

        newTeam.set(JsonParser.parseString("{\"team_id\":{\"name\":\"ops-2\"}}").getAsJsonObject());
        t.check("ops-2".equals(newTeam.team.name) && newTeam.team.getId() != null,
                l("an object for an existing related model updates it in place"));
        newTeam.tryUpdate();
        t.equal(db.query(MeTeam.class).where("name", "ops-2").tryCount(), 1L, l("foreignUpdate saves the related model"));

        Member reloaded = db.query(Member.class).where("id", newTeam.getId()).tryGet().get(0);
        t.check(reloaded.team != null && "ops-2".equals(reloaded.team.name), l("the foreign model is loaded with the owner"));
        byId.set(JsonParser.parseString("{\"team_id\":null}").getAsJsonObject());
        t.check(byId.team == null, l("JSON null clears a foreign model"));
    }

    // ------------------------------------------------------------------ nested JSON column

    private void nestedJsonColumn() throws Exception {
        Member member = new Member();
        member.setDatabase(db);
        member.name = "nested";
        member.set(JsonParser.parseString("{\"profile\":{\"bio\":\"hi\",\"level\":3}}").getAsJsonObject());
        t.check(member.profile != null && "hi".equals(member.profile.bio) && Integer.valueOf(3).equals(member.profile.level),
                l("a nested model is read from a JSON object"));
        member.tryInsert();
        Member read = db.query(Member.class).where("id", member.getId()).tryGet().get(0);
        t.check(read.profile != null && "hi".equals(read.profile.bio), l("a nested model survives the round trip as JSON text"));

        db.tryExecuteUpdate("UPDATE me_members SET profile = ? WHERE id = ?", "{not json", member.getId());
        PrintStream out = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        Member broken;
        try {
            System.setOut(new PrintStream(captured, true));
            broken = db.query(Member.class).where("id", member.getId()).tryGet().get(0);
        } finally {
            System.setOut(out);
        }
        t.check(broken.profile == null || broken.profile.bio == null, l("text that is not JSON leaves the nested model empty"));
        t.equal(captured.toString().trim(), "", l("an unreadable nested model prints nothing to standard output"));
    }

    // ------------------------------------------------------------------ seeders

    private void seederFailures() throws Exception {
        long before = db.query(Person.class).tryCount();
        t.check(!SeederUtil.json(db, Person.class, new ByteArrayInputStream("{not json".getBytes(StandardCharsets.UTF_8))),
                l("SeederUtil.json(InputStream) returns false for invalid JSON"));
        t.check(!SeederUtil.json(db, Arrays.asList(Person.class), new ByteArrayInputStream("[1,2]".getBytes(StandardCharsets.UTF_8))),
                l("SeederUtil.json(models, InputStream) returns false when the root is not an object"));
        t.check(SeederUtil.json(db, Person.class, JsonParser.parseString("[{\"name\":\"Seed\",\"age\":3}]").getAsJsonArray()),
                l("SeederUtil.json(JsonArray) inserts the rows"));
        t.equal(db.query(Person.class).tryCount(), before + 1, l("exactly one row was seeded"));
    }
}
