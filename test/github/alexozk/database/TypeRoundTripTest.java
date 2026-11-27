package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.lang.reflect.Field;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Every supported Java type is written with edge values (extremes, NULL, empty, unicode, binary, pre-1970 dates),
 * read back through a model query, updated, filtered with {@code Query.where} and round-tripped through JSON.
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL. Running it also with
 * {@code -Duser.timezone=America/Sao_Paulo} exercises time zone handling.</p>
 */
public final class TypeRoundTripTest {

    public enum Color {
        RED, GREEN, BLUE
    }

    @Table("rt_types")
    public static class Types extends ModelSerial<Types> {

        @Column("s") public String s;
        @Column(value = "txt", text = true) public String txt;
        @Column("i") public Integer i;
        @Column("pi") public int pi;
        @Column("l") public Long l;
        @Column("sh") public Short sh;
        @Column("d") public Double d;
        @Column("f") public Float f;
        @Column("b") public Boolean b;
        @Column("c") public Character c;
        @Column("dt") public java.sql.Date dt;
        @Column("ts") public Timestamp ts;
        @Column("tm") public Time tm;
        @Column("ud") public java.util.Date ud;
        @Column("en") public Color en;
        @Column("bytes") public byte[] bytes;
        @Column("jo") public JsonObject jo;
        @Column("ja") public JsonArray ja;
        @Column("arr") public String[] arr;
        @Column(value = "li", listType = Long.class) public List<Long> li;
    }

    @Table("rt_money")
    public static class Money extends ModelSerial<Money> {

        /** Documented as "10 digits, 2 after the point". */
        @Column(value = "price", numeric = 10, decimal = 2) public Double price;
    }

    private static final String[] FIELDS = {"s", "txt", "i", "pi", "l", "sh", "d", "f", "b", "c", "dt", "ts", "tm",
        "ud", "en", "bytes", "jo", "ja", "arr", "li"};

    private final TestKit t;
    private final Database db;
    private final String target;

    private TypeRoundTripTest(TestKit t, Database db, String target) {
        this.t = t;
        this.db = db;
        this.target = target;
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        TestKit t = new TestKit("TypeRoundTripTest " + target + " tz=" + java.util.TimeZone.getDefault().getID());
        Database db = TestKit.open(args);
        TypeRoundTripTest test = new TypeRoundTripTest(t, db, target);
        try {
            TestKit.quietly(() -> Migration.drop(db, Types.class, Money.class));
            Migration.migrate(db, Types.class);
            Map<String, Types> profiles = profiles();
            Map<String, Long> ids = test.insertAndRead(profiles);
            test.updateBetweenProfiles(profiles, ids);
            test.whereByValue(profiles.get("baseline"));
            test.jsonRoundTrip(profiles);
            test.numericPrecision();
        } finally {
            TestKit.quietly(() -> Migration.drop(db, Types.class, Money.class));
            db.tryDisconnect();
        }
        t.done();
    }

    // ------------------------------------------------------------------ profiles of edge values

    static Map<String, Types> profiles() {
        Map<String, Types> map = new LinkedHashMap<>();

        Types base = new Types();
        base.s = "Ana";
        base.txt = "short text";
        base.i = 42;
        base.pi = 7;
        base.l = 9007199254740993L;
        base.sh = (short) 12;
        base.d = 3.25;
        base.f = 1.5f;
        base.b = true;
        base.c = 'Z';
        base.dt = java.sql.Date.valueOf("2024-02-29");
        base.ts = Timestamp.valueOf("2024-02-29 13:45:10.123");
        base.tm = Time.valueOf("13:45:00");
        base.ud = new java.util.Date(Timestamp.valueOf("2024-02-29 13:45:10.123").getTime());
        base.en = Color.GREEN;
        base.bytes = new byte[]{1, 2, 3};
        base.jo = JsonParser.parseString("{\"theme\":\"dark\",\"size\":3}").getAsJsonObject();
        base.ja = JsonParser.parseString("[1,\"two\"]").getAsJsonArray();
        base.arr = new String[]{"java", "jdbc"};
        base.li = new ArrayList<>(Arrays.asList(1L, 2L, 3L));
        map.put("baseline", base);

        Types max = new Types();
        max.s = repeat("é", 255);
        max.txt = repeat("0123456789", 10_000);
        max.i = Integer.MAX_VALUE;
        max.pi = Integer.MIN_VALUE;
        max.l = Long.MAX_VALUE;
        max.sh = Short.MAX_VALUE;
        max.d = Math.PI;
        max.f = 123456.79f;
        max.b = false;
        max.c = 'ç';
        max.dt = java.sql.Date.valueOf("9999-12-31");
        max.ts = Timestamp.valueOf("2038-01-19 03:14:08.999");
        max.tm = Time.valueOf("23:59:59");
        max.ud = new java.util.Date(Timestamp.valueOf("2099-12-31 23:59:59.999").getTime());
        max.en = Color.BLUE;
        max.bytes = allBytes();
        max.jo = JsonParser.parseString("{\"nested\":{\"list\":[1,2,{\"q\":\"ç\\\"'\"}]},\"n\":null}")
                .getAsJsonObject();
        max.ja = JsonParser.parseString("[[],{},null,1.5,\"日本\"]").getAsJsonArray();
        max.arr = new String[]{"a,b", "c\"d", "", "日本", "[x]"};
        max.li = new ArrayList<>(Arrays.asList(Long.MAX_VALUE, -1L, 0L));
        map.put("max", max);

        Types min = new Types();
        min.s = "";
        min.txt = "";
        min.i = Integer.MIN_VALUE;
        min.pi = 0;
        min.l = Long.MIN_VALUE;
        min.sh = Short.MIN_VALUE;
        min.d = -0.1;
        min.f = 0.1f;
        min.b = false;
        min.c = ' ';
        min.dt = java.sql.Date.valueOf("1900-01-01");
        min.ts = Timestamp.valueOf("1969-12-31 23:59:59.999");
        min.tm = Time.valueOf("00:00:00");
        min.ud = new java.util.Date(-1L);
        min.en = Color.RED;
        min.bytes = new byte[0];
        min.jo = new JsonObject();
        min.ja = new JsonArray();
        min.arr = new String[0];
        min.li = new ArrayList<>();
        map.put("min", min);

        Types specials = new Types();
        specials.s = "O'Brien \"x\" \\ %_ ; DROP TABLE rt_types; --";
        specials.txt = "line1\nline2\ttab\r\n🎉 emoji 日本語";
        specials.i = 0;
        specials.pi = -1;
        specials.l = 0L;
        specials.sh = (short) 0;
        specials.d = 1e-10;
        specials.f = -2.5f;
        specials.b = true;
        specials.c = '\'';
        specials.dt = java.sql.Date.valueOf("1969-12-31");
        specials.ts = Timestamp.valueOf("1970-01-01 00:00:00.0");
        specials.tm = Time.valueOf("12:00:00");
        specials.ud = new java.util.Date(0L);
        specials.en = Color.GREEN;
        specials.bytes = new byte[]{0, (byte) 0xFF, 0, 39, 92};
        specials.jo = JsonParser.parseString("{\"sql\":\"'; DROP TABLE x; --\"}").getAsJsonObject();
        specials.ja = JsonParser.parseString("[\"\\\\\",\"\\n\"]").getAsJsonArray();
        specials.arr = new String[]{"'", "\\", "\n"};
        specials.li = new ArrayList<>(Collections.singletonList(-9007199254740993L));
        map.put("specials", specials);

        Types nulls = new Types();
        nulls.pi = 5;
        map.put("nulls", nulls);
        return map;
    }

    // ------------------------------------------------------------------ insert / select

    private Map<String, Long> insertAndRead(Map<String, Types> profiles) throws Exception {
        Map<String, Long> ids = new LinkedHashMap<>();
        for (Map.Entry<String, Types> entry : profiles.entrySet()) {
            Types row = copy(entry.getValue());
            row.setDatabase(db);
            try {
                row.tryInsert();
            } catch (Exception error) {
                t.check(false, target + " insert profile '" + entry.getKey() + "' | " + rootCause(error));
                continue;
            }
            ids.put(entry.getKey(), row.id);
            Types read = db.query(Types.class).where("id", row.id).tryFirst();
            compareAll("insert+select '" + entry.getKey() + "'", entry.getValue(), read);
        }
        return ids;
    }

    private void updateBetweenProfiles(Map<String, Types> profiles, Map<String, Long> ids) throws Exception {
        String[][] transitions = {{"baseline", "max"}, {"max", "nulls"}, {"nulls", "specials"}, {"min", "baseline"}};
        for (String[] step : transitions) {
            Long id = ids.get(step[0]);
            if (id == null) {
                continue;
            }
            Types row = db.query(Types.class).where("id", id).tryFirst();
            Types next = profiles.get(step[1]);
            for (String name : FIELDS) {
                Field field = Types.class.getField(name);
                field.set(row, field.get(next));
            }
            try {
                t.check(row.tryUpdate(), target + " update '" + step[0] + "' -> '" + step[1] + "' reports success");
            } catch (Exception error) {
                t.check(false, target + " update '" + step[0] + "' -> '" + step[1] + "' | " + rootCause(error));
                continue;
            }
            Types read = db.query(Types.class).where("id", id).tryFirst();
            compareAll("update '" + step[0] + "' -> '" + step[1] + "'", next, read);
        }
    }

    // ------------------------------------------------------------------ Query.where with Java values

    private void whereByValue(Types base) throws Exception {
        Types row = copy(base);
        row.s = "where-probe";
        row.setDatabase(db);
        row.tryInsert();
        Object[][] probes = {
            {"i", base.i}, {"l", base.l}, {"sh", base.sh}, {"d", base.d}, {"f", base.f}, {"b", base.b},
            {"c", base.c}, {"dt", base.dt}, {"ts", base.ts}, {"tm", base.tm}, {"ud", base.ud}, {"en", base.en},
            {"bytes", base.bytes}
        };
        for (Object[] probe : probes) {
            String column = (String) probe[0];
            Object value = probe[1];
            String label = target + " Query.where(\"" + column + "\", " + value.getClass().getSimpleName()
                    + ") finds the row written by the model";
            try {
                long found = db.query().table("rt_types").where("s", "where-probe").where(column, value).tryCount();
                t.check(found == 1, label + (found == 1 ? "" : " | count=" + found));
            } catch (Exception error) {
                t.check(false, label + " | " + rootCause(error));
            }
        }
        try {
            Types found = db.query(Types.class).where("s", "where-probe")
                    .query(JsonParser.parseString("{\"where\":{\"en\":\"GREEN\",\"ts\":\"2024-02-29T13:45:10.123\"}}")
                            .getAsJsonObject()).tryFirst();
            t.check(found != null, target + " QueryModel JSON filter on enum and timestamp finds the row");
        } catch (Exception error) {
            t.check(false, target + " QueryModel JSON filter on enum and timestamp | " + rootCause(error));
        }
    }

    // ------------------------------------------------------------------ JSON round trip

    private void jsonRoundTrip(Map<String, Types> profiles) throws Exception {
        for (Map.Entry<String, Types> entry : profiles.entrySet()) {
            JsonObject json = entry.getValue().toJson();
            Types back = new Types().set(json);
            compareAll("toJson -> set(json) '" + entry.getKey() + "'", entry.getValue(), back);
        }
        Types withSeconds = new Types();
        withSeconds.tm = Time.valueOf("08:30:45");
        Types back = new Types().set(withSeconds.toJson());
        t.equal(back.tm == null ? null : back.tm.toString(), "08:30:45", "JSON keeps the seconds of a Time");
    }

    // ------------------------------------------------------------------ numeric precision

    private void numericPrecision() throws Exception {
        try {
            Migration.migrate(db, Money.class);
            Money money = new Money();
            money.price = 12345678.91;
            money.setDatabase(db);
            money.tryInsert();
            Money read = db.query(Money.class).where("id", money.id).tryFirst();
            t.equal(read.price, 12345678.91, target + " @Column(numeric = 10, decimal = 2) stores 12345678.91");
        } catch (Exception error) {
            t.check(false, target + " @Column(numeric = 10, decimal = 2) creates a DECIMAL(10,2) column | "
                    + rootCause(error));
        }
    }

    // ------------------------------------------------------------------ comparison helpers

    private void compareAll(String label, Types expected, Types actual) throws Exception {
        if (actual == null) {
            t.check(false, target + " " + label + " | row not found");
            return;
        }
        for (String name : FIELDS) {
            Field field = Types.class.getField(name);
            Object e = field.get(expected);
            Object a = field.get(actual);
            boolean ok = same(e, a);
            t.check(ok, target + " " + label + ": " + name + " (" + field.getType().getSimpleName() + ")"
                    + (ok ? "" : " | returned=" + show(a) + " | expected=" + show(e)));
        }
    }

    static boolean same(Object e, Object a) {
        if (e == null || a == null) {
            return e == a;
        }
        if (e instanceof Timestamp && a instanceof java.util.Date) {
            return ((Timestamp) e).getTime() == ((java.util.Date) a).getTime();
        }
        if (e instanceof java.sql.Date) {
            return e.toString().equals(a.toString());
        }
        if (e instanceof Time) {
            return e.toString().equals(a.toString());
        }
        if (e instanceof java.util.Date && a instanceof java.util.Date) {
            return ((java.util.Date) e).getTime() == ((java.util.Date) a).getTime();
        }
        if (e instanceof Double && a instanceof Double) {
            return Double.compare((Double) e, (Double) a) == 0;
        }
        if (e instanceof Float && a instanceof Float) {
            return Float.compare((Float) e, (Float) a) == 0;
        }
        return Objects.deepEquals(e, a);
    }

    static String show(Object value) {
        if (value == null) {
            return "null";
        }
        String text;
        if (value instanceof byte[]) {
            byte[] bytes = (byte[]) value;
            text = "byte[" + bytes.length + "]" + Arrays.toString(Arrays.copyOf(bytes, Math.min(bytes.length, 8)));
        } else if (value.getClass().isArray()) {
            text = Arrays.deepToString(new Object[]{value});
        } else if (value instanceof java.util.Date) {
            text = value + " (" + ((java.util.Date) value).getTime() + " ms, " + value.getClass().getSimpleName() + ")";
        } else {
            text = value + " (" + value.getClass().getSimpleName() + ")";
        }
        return text.length() > 120 ? text.substring(0, 120) + "...(" + text.length() + " chars)" : text;
    }

    static Types copy(Types source) throws Exception {
        Types copy = new Types();
        for (String name : FIELDS) {
            Field field = Types.class.getField(name);
            field.set(copy, field.get(source));
        }
        return copy;
    }

    static String rootCause(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        String text = cause.toString();
        return text.length() > 220 ? text.substring(0, 220) + "..." : text;
    }

    private static byte[] allBytes() {
        byte[] bytes = new byte[256];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) i;
        }
        return bytes;
    }

    private static String repeat(String text, int times) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < times; i++) {
            sb.append(text);
        }
        return sb.toString();
    }
}
