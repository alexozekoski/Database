package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.sql.Timestamp;
import java.util.Arrays;
import java.util.List;

/** JSON {@literal <->} Model {@literal <->} SQL conversion for every built-in Cast, persisted through SQLite. */
public final class ModelJsonCastTest {

    @Table("cast_samples")
    public static class Sample extends ModelSerial<Sample> {

        @Column("text_value")
        public String text;

        @Column("int_value")
        public Integer integer;

        @Column("primitive_int")
        public int primitiveInt;

        @Column("long_value")
        public Long longValue;

        @Column("double_value")
        public Double doubleValue;

        @Column("float_value")
        public Float floatValue;

        @Column("short_value")
        public Short shortValue;

        @Column("bool_value")
        public Boolean bool;

        @Column("char_value")
        public Character character;

        @Column("date_value")
        public java.sql.Date date;

        @Column("timestamp_value")
        public Timestamp timestamp;

        @Column("json_value")
        public JsonObject json;

        @Column("json_array")
        public JsonArray jsonArray;

        @Column("tags")
        public String[] tags;

        @Column(value = "scores", listType = Integer.class)
        public List<Integer> scores;

        @Column("payload")
        public byte[] payload;

        @Column(value = "display", name = "displayName")
        public String display;

        @Column(value = "hidden", json = false)
        public String hidden;

        @Column(value = "server_value", fill = false)
        public String serverValue;

        @Column(value = "short_text", varchar = 5)
        public String shortText;
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ModelJsonCastTest");
        SQLite db = TestKit.memory();
        try {
            Migration.migrate(db, Sample.class);
            Sample sample = fromJson(t);
            toJson(t, sample);
            persistence(t, db, sample);
            lists(t, db);
            helpers(t);
        } finally {
            db.tryDisconnect();
        }
        t.done();
    }

    private static JsonObject input() {
        return JsonParser.parseString("{"
                + "\"text_value\":\"Olá, \\\"mundo\\\"\","
                + "\"int_value\":42,"
                + "\"primitive_int\":7,"
                + "\"long_value\":9007199254740993,"
                + "\"double_value\":3.25,"
                + "\"float_value\":1.5,"
                + "\"short_value\":12,"
                + "\"bool_value\":true,"
                + "\"char_value\":\"Z\","
                + "\"date_value\":\"2024-02-29\","
                + "\"timestamp_value\":\"2024-02-29T13:45:10.123\","
                + "\"json_value\":{\"theme\":\"dark\",\"size\":3},"
                + "\"json_array\":[1,\"two\",{\"three\":3}],"
                + "\"tags\":[\"java\",\"jdbc\"],"
                + "\"scores\":[10,20,30],"
                + "\"displayName\":\"Shown\","
                + "\"hidden\":\"not-in-json\","
                + "\"server_value\":\"ignored-by-fill\","
                + "\"short_text\":\"abcdefgh\""
                + "}").getAsJsonObject();
    }

    private static Sample fromJson(TestKit t) {
        Sample sample = new Sample().set(input());
        t.equal(sample.text, "Olá, \"mundo\"", "String with unicode and quotes");
        t.equal(sample.integer, 42, "Integer");
        t.equal(sample.primitiveInt, 7, "Primitive int");
        t.equal(sample.longValue, 9007199254740993L, "Long beyond double precision");
        t.equal(sample.doubleValue, 3.25, "Double");
        t.equal(sample.floatValue, 1.5f, "Float");
        t.equal(sample.shortValue, (short) 12, "Short");
        t.equal(sample.bool, Boolean.TRUE, "Boolean");
        t.equal(sample.character, 'Z', "Character");
        t.equal(sample.date, java.sql.Date.valueOf("2024-02-29"), "java.sql.Date from yyyy-MM-dd");
        t.equal(sample.timestamp, Timestamp.valueOf("2024-02-29 13:45:10.123"), "Timestamp from ISO string");
        t.equal(sample.json.get("theme").getAsString(), "dark", "JsonObject");
        t.equal(sample.jsonArray.size(), 3, "JsonArray");
        t.equal(sample.tags, new String[]{"java", "jdbc"}, "String[] from JSON array");
        t.equal(sample.scores, Arrays.asList(10, 20, 30), "List<Integer> via listType");
        t.equal(sample.display, "Shown", "Column name() alias is read from JSON");
        t.equal(sample.hidden, "not-in-json", "json=false still accepts input");
        t.equal(sample.serverValue, null, "fill=false columns are ignored by set(json)");

        Sample forced = new Sample().set(input(), true);
        t.equal(forced.serverValue, "ignored-by-fill", "set(json, true) forces fill=false columns");
        Sample only = new Sample().set(input(), "text_value", "int_value");
        t.check(only.text != null && only.integer == 42 && only.doubleValue == null, "set(json, fields) limits the fields");
        Sample nulls = new Sample().set(JsonParser.parseString("{\"int_value\":null,\"primitive_int\":null}").getAsJsonObject());
        t.check(nulls.integer == null && nulls.primitiveInt == 0, "JSON null clears wrappers and keeps primitive defaults");
        return sample;
    }

    private static void toJson(TestKit t, Sample sample) {
        JsonObject json = sample.toJson();
        t.check(!json.has("hidden"), "json=false columns are omitted from toJson()");
        t.check(json.has("displayName") && !json.has("display"), "toJson uses name() alias");
        t.equal(json.get("long_value").getAsLong(), 9007199254740993L, "Long survives toJson");
        t.equal(json.get("date_value").getAsString(), "2024-02-29T00:00:00.000", "Date uses ISO format");
        t.equal(json.get("timestamp_value").getAsString(), "2024-02-29T13:45:10.123", "Timestamp keeps milliseconds");
        t.equal(json.get("tags").toString(), "[\"java\",\"jdbc\"]", "Array becomes JSON array");
        t.equal(json.get("scores").toString(), "[10,20,30]", "List becomes JSON array");
        t.check(json.get("json_value").isJsonObject(), "JsonObject stays an object");
        t.check(json.get("id").isJsonNull(), "Unset wrapper becomes JsonNull");
        t.check(sample.toJson(true).has("hidden"), "toJson(true) forces json=false columns");
        t.equal(sample.toJson("text_value", "int_value").keySet().toString(), "[text_value, int_value]", "toJson(columns)");
        t.check(sample.toJsonString(true).contains("\n  \"text_value\""), "toJsonString(true) pretty-prints");
        t.check(!sample.toJsonString().contains("\n"), "toJsonString() is compact");
        Sample roundTrip = new Sample().set(json);
        t.check(roundTrip.toJson().equals(json), "toJson -> set(json) -> toJson round-trip is stable");
    }

    private static void persistence(TestKit t, SQLite db, Sample sample) throws Exception {
        sample.setDatabase(db);
        sample.payload = new byte[]{0, 1, 2, (byte) 255};
        sample.tryInsert();
        JsonArray rows = db.executeAsJson("SELECT json_value, tags, scores FROM cast_samples WHERE id = ?", sample.id);
        JsonObject raw = rows.get(0).getAsJsonObject();
        t.equal(JsonParser.parseString(raw.get("json_value").getAsString()), sample.json, "JsonObject is stored as JSON text");
        t.equal(raw.get("tags").getAsString(), "[\"java\",\"jdbc\"]", "Array is stored as JSON text");
        byte[][] blob = new byte[1][];
        db.tryExecute(rs -> {
            if (rs.next()) {
                blob[0] = rs.getBytes(1);
            }
        }, "SELECT payload FROM cast_samples WHERE id = ?", sample.id);
        t.equal(blob[0], sample.payload, "byte[] is stored as BLOB (read-back: KnownBugsTest BUG-10)");

        Sample read = db.query(Sample.class).tryGet(sample.id);
        t.equal(read.text, sample.text, "Persisted String");
        t.equal(read.integer, 42, "Persisted Integer");
        t.equal(read.primitiveInt, 7, "Persisted primitive int");
        t.equal(read.longValue, 9007199254740993L, "Persisted Long");
        t.equal(read.doubleValue, 3.25, "Persisted Double");
        t.equal(read.floatValue, 1.5f, "Persisted Float");
        t.equal(read.shortValue, (short) 12, "Persisted Short");
        t.equal(read.bool, Boolean.TRUE, "Persisted Boolean");
        t.equal(read.character, 'Z', "Persisted Character");
        t.equal(read.date, sample.date, "Persisted java.sql.Date");
        t.equal(read.timestamp, sample.timestamp, "Persisted Timestamp");
        t.equal(read.json, sample.json, "Persisted JsonObject");
        t.equal(read.jsonArray, sample.jsonArray, "Persisted JsonArray");
        t.equal(read.tags, sample.tags, "Persisted String[]");
        t.equal(read.scores, sample.scores, "Persisted List<Integer>");
        t.equal(read.display, "Shown", "Persisted aliased column");
        t.equal(read.hidden, "not-in-json", "json=false columns are still persisted");

        read.bool = false;
        read.tags = new String[0];
        read.scores = null;
        read.tryUpdate();
        Sample updated = db.query(Sample.class).tryGet(sample.id);
        t.equal(updated.bool, Boolean.FALSE, "Boolean false persists");
        t.equal(updated.tags, new String[0], "Empty array persists");
        t.equal(updated.scores, null, "Null list persists");
        t.equal(db.query(Sample.class).where("bool_value", false).tryCount(), 1L, "Boolean value used as filter");
    }

    private static void lists(TestKit t, SQLite db) {
        ModelList<Sample> list = new ModelList<>(Sample.class);
        list.set(JsonParser.parseString("[{\"text_value\":\"a\"},{\"text_value\":\"b\",\"int_value\":2}]").getAsJsonArray());
        t.equal(list.size(), 2, "ModelList.set(JsonArray) creates one model per object");
        t.equal(list.get(1).integer, 2, "ModelList.set fills typed values");
        t.equal(list.toJson().size(), 2, "ModelList.toJson");
        t.check(list.toJsonString(true).startsWith("[\n"), "ModelList.toJsonString(true) pretty-prints");
    }

    private static void helpers(TestKit t) {
        Sample sample = new Sample();
        sample.shortText = "abcdefgh";
        sample.text = "x".repeat(300);
        sample.cutOffStringLength("short_text");
        t.equal(sample.shortText, "abcde", "cutOffStringLength honours varchar()");
        t.equal(sample.text.length(), 300, "cutOffStringLength(columns) touches only the listed columns");
        sample.cutOffStringLength();
        t.equal(sample.text.length(), 255, "cutOffStringLength() uses DEFAULT_VARCHAR_SIZE");
    }
}
