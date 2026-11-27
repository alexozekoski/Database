package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelList;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.ModelUtil;
import github.alexozk.database.model.Table;
import github.alexozk.database.model.cast.CastByte;
import github.alexozk.database.model.cast.CastUtil;
import github.alexozk.database.validation.Invalid;
import github.alexozk.database.validation.Validation;
import github.alexozk.database.validation.Validator;
import github.alexozk.database.validation.primitive.ValidationCustom;
import github.alexozk.database.validation.primitive.ValidationLong;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Date;
import java.util.List;

/**
 * Conversions and helpers that no other suite reaches:
 * <ul>
 * <li>dates and times in {@link CastUtil}: every text format, epoch numbers of any numeric type, JSON values, the
 * local wall-clock helpers, and dates SQLite stores as text (its own {@code CURRENT_TIMESTAMP} included);</li>
 * <li>{@code @ValidationLong} limits, value lists and sizes, and {@code @ValidationCustom} rules that fail;</li>
 * <li>{@code byte[]}, {@code Byte[]} and {@code List<Byte>} read back from a {@code Blob}, text or a number;</li>
 * <li>{@link ModelList}: constructors, typed arrays, columns, JSON, {@code set}, {@code save} and {@code delete};</li>
 * <li>methods no suite called: {@code Model.create}, {@code Table.serial}, {@code Table.setDatabase},
 * {@code PoolDynamicDatabase.setName}, {@code Database.setCon} and small accessors.</li>
 * </ul>
 *
 * <p>Every check states the expected behaviour; a failing check is a defect of the library, not of the test.
 * Runs on an in-memory SQLite database.</p>
 */
public final class HelpersAndConversionsTest {

    // ------------------------------------------------------------------ models

    @Table("hc_dates")
    public static class Dates extends Model<Dates> {

        @Column(value = "id", primary = true) public Integer id;
        @Column("ts") public Timestamp ts;
        @Column("d") public java.sql.Date d;
        @Column("t") public Time t;
        @Column("du") public Date du;
    }

    public static class Calls {

        static int seen;
        static Object lastValue;
    }

    /** Fails on purpose. */
    public static class Crashing implements Validation<Model, Object> {

        @Override
        public void valid(Model model, Field field, github.alexozk.database.model.Column column, Object value, Validator validator) {
            throw new IllegalStateException("broken rule");
        }
    }

    /** Has no constructor without arguments, so it cannot be created. */
    public static class NoDefaultConstructor implements Validation<Model, Object> {

        public NoDefaultConstructor(String unused) {
        }

        @Override
        public void valid(Model model, Field field, github.alexozk.database.model.Column column, Object value, Validator validator) {
        }
    }

    /** Records what it receives and accepts everything. */
    public static class Recording implements Validation<Model, Object> {

        @Override
        public void valid(Model model, Field field, github.alexozk.database.model.Column column, Object value, Validator validator) {
            Calls.seen++;
            Calls.lastValue = value;
        }
    }

    @Table("hc_numbers")
    public static class Numbers extends ModelSerial<Numbers> {

        @ValidationLong(min = 1, max = 100)
        @Column("amount") public Long amount;
        @ValidationLong(value = {5, 10})
        @Column("choice") public Long choice;
        @ValidationLong(minVolume = "1k", maxVolume = "1m")
        @Column("size") public Long size;
        @ValidationLong(maxVolume = "lots")
        @Column("bogus") public Long bogus;
        @ValidationLong(min = 0)
        @Column("plain") public long plain;
        @ValidationCustom({Recording.class, Recording.class})
        @Column("recorded") public String recorded;
    }

    @Table("hc_custom")
    public static class CrashingRule extends ModelSerial<CrashingRule> {

        @ValidationCustom(Crashing.class)
        @Column("code") public String code;
    }

    @Table("hc_custom")
    public static class UncreatableRule extends ModelSerial<UncreatableRule> {

        @ValidationCustom(NoDefaultConstructor.class)
        @Column("code") public String code;
    }

    @Table("hc_bytes")
    public static class Bytes extends Model<Bytes> {

        @Column(value = "id", primary = true) public Integer id;
        @Column("raw") public byte[] raw;
        @Column("boxed") public Byte[] boxed;
        @Column(value = "listed", listType = Byte.class) public List<Byte> listed;
    }

    @Table("hc_items")
    public static class Item extends ModelSerial<Item> {

        @Column(value = "name", unique = true) public String name;
        @Column("qty") public Integer qty;
        @Column(value = "secret", fill = false) public String secret;
    }

    // ------------------------------------------------------------------ runner

    private final TestKit t;
    private final SQLite db;

    private HelpersAndConversionsTest(TestKit t, SQLite db) {
        this.t = t;
        this.db = db;
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("HelpersAndConversionsTest");
        SQLite db = TestKit.memory();
        HelpersAndConversionsTest test = new HelpersAndConversionsTest(t, db);
        try {
            test.dateTexts();
            test.jsonDates();
            test.wallClock();
            test.sqlValues();
            test.textDatesInSqlite();
            test.longValidation();
            test.customRules();
            test.bytesFromSql();
            test.bytesInSqlite();
            test.modelList();
            test.modelListWithDatabase();
            test.neverCalled();
        } finally {
            db.tryDisconnect();
        }
        t.done();
    }

    private static Calendar calendar(Date date) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTime(date);
        return calendar;
    }

    /** {@code yyyy-MM-dd HH:mm:ss} in the local time zone, or {@code null}. */
    private static String local(Date date) {
        return date == null ? null : new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(date);
    }

    private static boolean sameDay(Date date, int year, int month, int day) {
        if (date == null) {
            return false;
        }
        Calendar c = calendar(date);
        return c.get(Calendar.YEAR) == year && c.get(Calendar.MONTH) + 1 == month && c.get(Calendar.DAY_OF_MONTH) == day;
    }

    /** Calls a static {@code CastUtil} conversion, returning the result or the exception it threw. */
    private static Object convert(String method, Object value) {
        try {
            Method m = CastUtil.class.getMethod(method, Object.class);
            return m.invoke(null, value);
        } catch (InvocationTargetException error) {
            return error.getCause();
        } catch (ReflectiveOperationException error) {
            return error;
        }
    }

    // ------------------------------------------------------------------ 9. dates and times

    private void dateTexts() {
        String[][] accepted = {
            {"2024-02-29T10:15:30.123Z", "ISO with milliseconds and Z"},
            {"2024-02-29T10:15:30.123+0000", "ISO with milliseconds and offset"},
            {"2024-02-29T10:15:30.123", "ISO with milliseconds"},
            {"2024-02-29T10:15:30Z", "ISO with Z"},
            {"2024-02-29T10:15:30-0300", "ISO with offset"},
            {"2024-02-29T10:15:30", "ISO without zone"},
            {"2024-02-29T10:15", "ISO without seconds"},
            {"2024-02-29 10:15:30.123", "SQL with milliseconds"},
            {"2024-02-29 10:15:30", "SQL"},
            {"2024-02-29 10:15", "SQL without seconds"},
            {"2024-02-29", "date only"},
            {"29/02/2024", "dd/MM/yyyy"},
            {"02/29/2024", "MM/dd/yyyy when dd/MM/yyyy is impossible"},
            {"2024/02/29", "yyyy/MM/dd"},
            {"  2024-02-29  ", "surrounding spaces"}};
        for (String[] text : accepted) {
            Date parsed = CastUtil.stringToDateUtil(text[0]);
            t.check(parsed != null && calendar(parsed).get(Calendar.YEAR) == 2024
                    && calendar(parsed).get(Calendar.MONTH) == Calendar.FEBRUARY,
                    "stringToDateUtil reads " + text[1] + " (" + text[0].trim() + ") | " + parsed);
        }
        t.check(sameDay(CastUtil.stringToDateUtil("03/04/2024"), 2024, 4, 3),
                "an ambiguous 03/04/2024 is read as dd/MM/yyyy (3 April)");
        Date sql = CastUtil.stringToDateUtil("2024-02-29 10:15:30");
        t.equal(local(sql), "2024-02-29 10:15:30", "text without a zone is read in the local time zone");
        for (String bad : new String[]{"2024-02-30", "2023-02-29", "2024-13-01", "31/02/2024", "2024-02-29 25:00",
            "2024-02-29T10:15:30junk", "abc", ""}) {
            t.equal(CastUtil.stringToDateUtil(bad), null, "stringToDateUtil refuses \"" + bad + "\" (null, no rollover)");
        }
        t.equal(CastUtil.stringToDateUtil(null), null, "stringToDateUtil(null) is null");
        Timestamp stamp = CastUtil.stringTimestamp("2024-02-29 10:15:30.250");
        t.check(stamp != null && "2024-02-29 10:15:30.25".equals(stamp.toString()), "stringTimestamp keeps the milliseconds | " + stamp);
        t.equal(CastUtil.stringTimestamp("not a date"), null, "stringTimestamp of text that is not a date is null");
    }

    private void jsonDates() throws Exception {
        t.equal(CastUtil.jsonDateUtil(new JsonPrimitive(86_400_000L)).getTime(), 86_400_000L, "jsonDateUtil reads epoch milliseconds");
        t.equal(CastUtil.jsonDate(new JsonPrimitive(86_400_000L)).getTime(), 86_400_000L, "jsonDate reads epoch milliseconds");
        t.equal(CastUtil.jsonTimestamp(new JsonPrimitive(1500L)).getTime(), 1500L, "jsonTimestamp reads epoch milliseconds");
        t.equal(CastUtil.jsonTime(new JsonPrimitive(1500L)).getTime(), 1500L, "jsonTime reads epoch milliseconds");
        t.check(CastUtil.jsonDateUtil(JsonNull.INSTANCE) == null && CastUtil.jsonDate(JsonNull.INSTANCE) == null
                && CastUtil.jsonTimestamp(JsonNull.INSTANCE) == null && CastUtil.jsonTime(JsonNull.INSTANCE) == null
                && CastUtil.jsonDateUtil(null) == null, "JSON null (or no value) is null for every JSON date type");
        t.check(sameDay(CastUtil.jsonDate(new JsonPrimitive("29/02/2024")), 2024, 2, 29), "jsonDate reads every text format");
        t.equal(CastUtil.jsonTimestamp(new JsonPrimitive("2024-02-30")), null, "jsonTimestamp refuses an impossible date");
        t.equal(String.valueOf(CastUtil.jsonTime(new JsonPrimitive("10:15"))), "10:15:00", "jsonTime reads HH:mm");
        t.equal(String.valueOf(CastUtil.jsonTime(new JsonPrimitive(" 10:15:30 "))), "10:15:30", "jsonTime reads HH:mm:ss");
        t.equal(String.valueOf(CastUtil.jsonTime(new JsonPrimitive("2024-02-29T10:15:30"))), "10:15:30",
                "jsonTime takes the time of a full date");
        t.equal(CastUtil.jsonTime(new JsonPrimitive("25:00")), null, "jsonTime refuses 25:00");
        t.equal(CastUtil.jsonTime(new JsonPrimitive("10:61:00")), null, "jsonTime refuses 10:61:00");
        t.equal(CastUtil.toJsonTime(Time.valueOf("08:05:09")).getAsString(), "08:05:09", "toJsonTime writes HH:mm:ss");
        t.check(CastUtil.toJsonTime(null).isJsonNull() && CastUtil.toJson((Date) null).isJsonNull(), "null dates become JSON null");
        Date sample = CastUtil.stringToDateUtil("2024-02-29T10:15:30.123");
        t.equal(CastUtil.toJson(sample).getAsString(), "2024-02-29T10:15:30.123", "toJson writes yyyy-MM-ddTHH:mm:ss.SSS");
        t.equal(CastUtil.jsonDateUtil(CastUtil.toJson(sample)), sample, "toJson and jsonDateUtil round-trip a date");
    }

    private void wallClock() {
        t.equal(local(CastUtil.timeToDateUtil(0)), "1970-01-01 00:00:00",
                "timeToDateUtil reads the milliseconds as a UTC wall-clock time and keeps it in the local zone");
        t.equal(local(CastUtil.timeToDate(0)), "1970-01-01 00:00:00", "timeToDate does the same for java.sql.Date");
        long july = 1720000000000L; // inside daylight saving time where it applies
        Calendar utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"));
        utc.setTimeInMillis(july);
        Calendar back = calendar(CastUtil.timeToDateUtil(july));
        t.check(back.get(Calendar.HOUR_OF_DAY) == utc.get(Calendar.HOUR_OF_DAY) && back.get(Calendar.MINUTE) == utc.get(Calendar.MINUTE),
                "timeToDateUtil keeps the wall-clock time on any day of the year");
    }

    private void sqlValues() {
        Timestamp stamp = Timestamp.valueOf("2024-02-29 10:15:30.123");
        java.sql.Date day = java.sql.Date.valueOf("2024-02-29");
        Time time = Time.valueOf("10:15:30");
        t.check(convert("toTimestamp", stamp) == stamp && convert("toDate", day) == day && convert("toTime", time) == time
                && convert("toDateUtil", stamp) == stamp, "a value of the right type is returned as it is");
        Date util = new Date(stamp.getTime());
        t.equal(((Date) convert("toTimestamp", util)).getTime(), stamp.getTime(), "toTimestamp(java.util.Date)");
        t.equal(((Date) convert("toDate", util)).getTime(), stamp.getTime(), "toDate(java.util.Date)");
        t.equal(((Date) convert("toTime", util)).getTime(), stamp.getTime(), "toTime(java.util.Date)");

        Object[] numbers = {1500L, 1500, (short) 1500, 1500.0, new java.math.BigDecimal("1500")};
        for (String method : new String[]{"toTimestamp", "toDate", "toTime", "toDateUtil"}) {
            for (Object number : numbers) {
                Object result = convert(method, number);
                t.check(result instanceof Date && ((Date) result).getTime() == 1500L,
                        method + " reads epoch milliseconds given as " + number.getClass().getSimpleName() + " | " + result);
            }
        }
        for (String method : new String[]{"toTimestamp", "toDate", "toTime", "toDateUtil"}) {
            t.equal(convert(method, null), null, method + "(null) is null");
            t.equal(convert(method, Boolean.TRUE), null, method + " of a value it does not know (Boolean) is null");
            Object full = convert(method, "2024-02-29 10:15:30.123");
            t.check(full instanceof Date, method + " reads yyyy-MM-dd HH:mm:ss.SSS | " + full);
            Object noMillis = convert(method, "2024-02-29 10:15:30");
            t.check(noMillis instanceof Date && local((Date) noMillis).startsWith("2024-02-29"),
                    method + " reads yyyy-MM-dd HH:mm:ss (SQLite CURRENT_TIMESTAMP) | " + noMillis);
        }
        for (String method : new String[]{"toTimestamp", "toDate", "toDateUtil"}) {
            Object dateOnly = convert(method, "2024-02-29");
            t.check(dateOnly instanceof Date && sameDay((Date) dateOnly, 2024, 2, 29),
                    method + " reads yyyy-MM-dd (SQLite CURRENT_DATE) | " + dateOnly);
        }
        Object timeOnly = convert("toTime", "10:15:30");
        t.check(timeOnly instanceof Time && "10:15:30".equals(timeOnly.toString()), "toTime reads HH:mm:ss (SQLite CURRENT_TIME) | " + timeOnly);
        Object half = convert("toTimestamp", "2024-02-29 10:15:30.5");
        t.check(half instanceof Timestamp && ((Timestamp) half).getNanos() == 500_000_000,
                "a fraction of one digit is tenths of a second (as Timestamp.toString writes it) | " + half);
        Object micro = convert("toTimestamp", "2024-02-29T10:15:30.123456");
        t.check(micro instanceof Timestamp && ((Timestamp) micro).getNanos() == 123_456_000, "microseconds are kept | " + micro);
        Object shortTime = convert("toTime", "10:15");
        t.check(shortTime instanceof Time && "10:15:00".equals(shortTime.toString()), "toTime reads HH:mm | " + shortTime);
        Object timeOfDate = convert("toTime", "2024-02-29 10:15:30");
        t.check(timeOfDate instanceof Time && "10:15:30".equals(timeOfDate.toString()), "toTime takes the time of a full date | " + timeOfDate);
        Object impossible = convert("toTimestamp", "2024-02-30 10:00:00");
        t.check(impossible instanceof Exception, "an impossible date is refused instead of rolling over | " + impossible);
        Object impossibleFraction = convert("toTimestamp", "2024-02-30 10:00:00.5");
        t.check(impossibleFraction instanceof Exception, "an impossible date with a fraction is refused too | " + impossibleFraction);
        Object junk = convert("toTimestamp", "junk");
        t.check(junk == null || junk instanceof Exception, "toTimestamp of text that is not a date does not invent a value | " + junk);
    }

    private void textDatesInSqlite() throws Exception {
        db.tryExecuteVoid("DROP TABLE IF EXISTS hc_dates");
        db.tryExecuteVoid("CREATE TABLE hc_dates (id INTEGER PRIMARY KEY, ts TIMESTAMP DEFAULT CURRENT_TIMESTAMP,"
                + " d DATE DEFAULT CURRENT_DATE, t TIME DEFAULT CURRENT_TIME, du DATETIME)");
        db.tryExecuteVoid("INSERT INTO hc_dates (id, du) VALUES (1, '2024-02-29 10:15:30')");
        Dates row = db.query(Dates.class).where("id", 1).tryFirst();
        t.check(row != null && row.ts != null, "a TIMESTAMP filled by SQLite's DEFAULT CURRENT_TIMESTAMP is read | " + (row == null ? null : row.ts));
        t.check(row != null && row.d != null, "a DATE filled by DEFAULT CURRENT_DATE is read | " + (row == null ? null : row.d));
        t.check(row != null && row.t != null, "a TIME filled by DEFAULT CURRENT_TIME is read | " + (row == null ? null : row.t));
        t.check(row != null && row.du != null && "2024-02-29 10:15:30".equals(local(row.du)),
                "a DATETIME written as text by another program is read | " + (row == null ? null : row.du));

        Dates saved = new Dates();
        saved.setDatabase(db);
        saved.id = 2;
        saved.ts = Timestamp.valueOf("2024-02-29 10:15:30.5");
        saved.d = java.sql.Date.valueOf("2024-02-29");
        saved.t = Time.valueOf("10:15:30");
        saved.du = saved.ts;
        saved.tryInsert();
        Dates read = db.query(Dates.class).where("id", 2).tryFirst();
        t.check(read != null && saved.ts.equals(read.ts) && "2024-02-29".equals(String.valueOf(read.d))
                && "10:15:30".equals(String.valueOf(read.t)) && read.du != null && read.du.getTime() == saved.ts.getTime(),
                "dates saved by a model are read back unchanged");
    }

    // ------------------------------------------------------------------ 10. validation

    private static boolean hasCode(JsonObject errors, String column, int code) {
        if (errors == null || !errors.has(column)) {
            return false;
        }
        for (com.google.gson.JsonElement item : errors.getAsJsonArray(column)) {
            if (item.getAsJsonObject().get("code").getAsInt() == code) {
                return true;
            }
        }
        return false;
    }

    private Numbers numbers() {
        Numbers n = new Numbers();
        n.setDatabase(db);
        n.amount = 50L;
        n.choice = 5L;
        n.size = 2048L;
        n.bogus = 123456789L;
        n.plain = 0;
        return n;
    }

    private void longValidation() {
        t.equal(numbers().validate(), null, "valid Long values pass");
        Numbers n = numbers();
        n.amount = 0L;
        JsonObject errors = n.validate();
        t.check(hasCode(errors, "amount", Invalid.CODE_MIN_VALUE), "@ValidationLong(min = 1) rejects 0 with CODE_MIN_VALUE");
        t.check(errors != null && errors.getAsJsonArray("amount").get(0).getAsJsonObject().get("meta").getAsLong() == 1L,
                "the error carries the limit as meta");
        n.amount = 101L;
        t.check(hasCode(n.validate(), "amount", Invalid.CODE_MAX_VALUE), "@ValidationLong(max = 100) rejects 101 with CODE_MAX_VALUE");
        n.amount = 1L;
        t.equal(n.validate(), null, "the minimum itself is accepted");
        n.amount = 100L;
        t.equal(n.validate(), null, "the maximum itself is accepted");
        n.amount = null;
        t.equal(n.validate(), null, "a null Long is not checked against the limits");

        n = numbers();
        n.choice = 7L;
        t.check(hasCode(n.validate(), "choice", Invalid.CODE_NOT_EXISTS), "@ValidationLong(value = {5, 10}) rejects 7");
        n.choice = 10L;
        t.equal(n.validate(), null, "@ValidationLong(value) accepts a listed value");

        n = numbers();
        n.size = 1023L;
        t.check(hasCode(n.validate(), "size", Invalid.CODE_MIN_VALUE), "minVolume = 1k rejects 1023");
        n.size = 1024L;
        t.equal(n.validate(), null, "minVolume = 1k accepts 1024");
        n.size = 1048576L;
        t.equal(n.validate(), null, "maxVolume = 1m accepts 1048576");
        n.size = 1048577L;
        JsonObject big = n.validate();
        t.check(hasCode(big, "size", Invalid.CODE_MAX_VALUE), "maxVolume = 1m rejects 1048577");
        t.check(big != null && "1m".equals(big.getAsJsonArray("size").get(0).getAsJsonObject().get("meta").getAsString()),
                "the size error carries the size as written (1m)");

        n = numbers();
        n.bogus = Long.MAX_VALUE;
        t.equal(n.validate(), null, "a size that cannot be read (maxVolume = \"lots\") does not reject anything");
        n = numbers();
        n.plain = -1;
        t.check(hasCode(n.validate(), "plain", Invalid.CODE_MIN_VALUE), "@ValidationLong also checks a primitive long field");
    }

    private void customRules() {
        Calls.seen = 0;
        Numbers n = numbers();
        n.recorded = "seen";
        n.validate();
        t.equal(Calls.seen, 2, "every rule listed in @ValidationCustom runs");
        t.equal(Calls.lastValue, "seen", "a custom rule receives the field value");

        CrashingRule crashing = new CrashingRule();
        crashing.setDatabase(db);
        crashing.code = "x";
        t.succeeds(crashing::validate, "a custom rule that throws does not make validate() throw");
        JsonObject crashed = crashing.validate();
        t.check(crashed != null, "a custom rule that throws does not let the value pass silently");
        t.check(hasCode(crashed, "code", Invalid.CODE_INVALID_VALUE), "the broken rule is reported as CODE_INVALID_VALUE");
        t.check(crashed != null && !crashed.toString().contains("broken rule") && crashed.toString().contains("Crashing"),
                "the error names the rule without exposing the exception message | " + crashed);

        UncreatableRule uncreatable = new UncreatableRule();
        uncreatable.setDatabase(db);
        uncreatable.code = "x";
        t.check(uncreatable.validate() != null, "a custom rule that cannot be created does not let the value pass silently");
    }

    // ------------------------------------------------------------------ 11. byte arrays

    private void bytesFromSql() throws Exception {
        CastByte cast = new CastByte();
        Field raw = Bytes.class.getField("raw");
        byte[] data = {1, 2, -1};
        Object fromBlob = cast.sqlToFieldArray(null, new ArrayList<>(), raw, byte.class, new javax.sql.rowset.serial.SerialBlob(data));
        t.check(fromBlob instanceof byte[] && Arrays.equals((byte[]) fromBlob, data), "a java.sql.Blob is read into byte[]");
        Object boxed = cast.sqlToFieldArray(null, new ArrayList<>(), raw, Byte.class, new javax.sql.rowset.serial.SerialBlob(data));
        t.check(boxed instanceof Byte[] && Arrays.equals((Byte[]) boxed, new Byte[]{1, 2, -1}), "a java.sql.Blob is read into Byte[]");
        Object text = cast.sqlToFieldArray(null, new ArrayList<>(), raw, byte.class, "ação");
        t.check(text instanceof byte[] && Arrays.equals((byte[]) text, "ação".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                "text is read as its UTF-8 bytes");
        Object number = cast.sqlToFieldArray(null, new ArrayList<>(), raw, byte.class, 7);
        t.check(number instanceof byte[] && Arrays.equals((byte[]) number, new byte[]{7}), "a number is read as one byte");
        t.equal(cast.sqlToFieldArray(null, new ArrayList<>(), raw, byte.class, null), null, "SQL NULL is null");
        t.equal(cast.sqlToFieldArray(null, new ArrayList<>(), raw, byte.class, Boolean.TRUE), null, "a value it does not know is null");
        Object same = cast.sqlToFieldArray(null, new ArrayList<>(), raw, byte.class, data);
        t.check(same instanceof byte[] && Arrays.equals((byte[]) same, data), "byte[] from the driver is kept");
    }

    private void bytesInSqlite() throws Exception {
        db.tryExecuteVoid("DROP TABLE IF EXISTS hc_bytes");
        db.tryExecuteVoid("CREATE TABLE hc_bytes (id INTEGER PRIMARY KEY, raw BLOB, boxed BLOB, listed BLOB)");
        db.tryExecuteVoid("INSERT INTO hc_bytes (id, raw, boxed, listed) VALUES (1, 'abc', 'abc', 'abc')");
        db.tryExecuteVoid("INSERT INTO hc_bytes (id, raw, boxed, listed) VALUES (2, 7, 7, 7)");
        db.tryExecuteVoid("INSERT INTO hc_bytes (id, raw, boxed, listed) VALUES (3, X'00FF10', X'00FF10', X'00FF10')");
        Bytes text = db.query(Bytes.class).where("id", 1).tryFirst();
        t.check(text != null && Arrays.equals(text.raw, new byte[]{97, 98, 99}) && Arrays.equals(text.boxed, new Byte[]{97, 98, 99})
                && Arrays.asList((byte) 97, (byte) 98, (byte) 99).equals(text.listed),
                "text stored in a BLOB column is read into byte[], Byte[] and List<Byte>");
        Bytes number = db.query(Bytes.class).where("id", 2).tryFirst();
        t.check(number != null && Arrays.equals(number.raw, new byte[]{7}) && Arrays.equals(number.boxed, new Byte[]{7})
                && Arrays.asList((byte) 7).equals(number.listed), "a number stored in a BLOB column is read as one byte");
        Bytes binary = db.query(Bytes.class).where("id", 3).tryFirst();
        t.check(binary != null && Arrays.equals(binary.raw, new byte[]{0, -1, 16}) && Arrays.equals(binary.boxed, new Byte[]{0, -1, 16})
                && Arrays.asList((byte) 0, (byte) -1, (byte) 16).equals(binary.listed), "binary data is read unchanged");
    }

    // ------------------------------------------------------------------ 12. ModelList

    private Item item(String name, Integer qty) {
        Item item = new Item();
        item.setDatabase(db);
        item.name = name;
        item.qty = qty;
        return item;
    }

    private void modelList() {
        ModelList<Item> empty = new ModelList<>(Item.class);
        t.check(empty.isEmpty() && empty.toArray().length == 0 && empty.toArray() instanceof Item[], "an empty list gives an empty Item[]");
        ModelList<Item> sized = new ModelList<>(Item.class, 50);
        t.check(sized.isEmpty(), "the capacity constructor creates an empty list");
        Item[] array = {item("a", 1), item("b", null)};
        ModelList<Item> list = ModelList.fromArray(array);
        t.check(list != null && list.size() == 2 && list.get(0) == array[0], "fromArray keeps the models in order");
        t.check(list != null && list.toArray() instanceof Item[] && list.toArray()[1] == array[1], "toArray returns an Item[] with the same models");
        t.equal(ModelList.fromArray((Item[]) null), null, "fromArray(null) is null");
        t.check(new ModelList<>(array).size() == 2, "the array constructor copies the models");

        t.equal(Arrays.asList(list.getColumn(String.class, "name")), Arrays.asList("a", "b"), "getColumn reads one column of every model");
        t.equal(Arrays.asList(list.getColumn(Integer.class, "qty")), Arrays.asList(1, null), "getColumn keeps null values");
        t.equal(list.getColumn(String.class, "missing"), null, "getColumn of an unknown column is null");
        t.equal(list.getColumn(Integer.class, "name"), null, "getColumn with a type that does not match is null");
        t.equal(list.getColumnAsList(String.class, "name"), Arrays.asList("a", "b"), "getColumnAsList reads one column");
        t.equal(list.getColumnAsList(String.class, "missing"), null, "getColumnAsList of an unknown column is null");
        List<Integer> wrong = list.getColumnAsList(Integer.class, "name");
        t.equal(wrong, null, "getColumnAsList with a type that does not match is null, like getColumn");

        JsonArray onlyName = list.toJson("name");
        t.check(onlyName.size() == 2 && onlyName.get(0).getAsJsonObject().keySet().equals(new java.util.HashSet<>(Arrays.asList("name"))),
                "toJson(columns) exports only the listed columns | " + onlyName);
        t.equal(list.toJson(new JsonObject()).size(), 2, "toJson(JsonObject) converts every model");
        String compact = list.toJsonString();
        t.check(compact.startsWith("[{") && !compact.contains("\n"), "toJsonString() is compact JSON");
        String pretty = list.toJsonString(true);
        t.check(pretty.contains("\n") && pretty.contains("\"qty\": null"), "toJsonString(true) is indented and keeps nulls");
        t.equal(JsonParser.parseString(pretty), JsonParser.parseString(compact), "both texts hold the same JSON");

        ModelList<Item> filled = new ModelList<>(Item.class);
        filled.set(JsonParser.parseString("[{\"name\":\"x\",\"qty\":3,\"secret\":\"s\"},{\"name\":\"y\"}]").getAsJsonArray());
        t.check(filled.size() == 2 && "x".equals(filled.get(0).name) && filled.get(0).qty == 3 && filled.get(0).secret == null,
                "set(JsonArray) appends one model per object, skipping fill = false columns");
        ModelList<Item> forced = new ModelList<>(Item.class);
        forced.set(JsonParser.parseString("[{\"name\":\"x\",\"secret\":\"s\"}]").getAsJsonArray(), true);
        t.check(forced.size() == 1 && "s".equals(forced.get(0).secret), "set(JsonArray, true) also fills fill = false columns");
        ModelList<Item> mixed = new ModelList<>(Item.class);
        t.succeeds(() -> mixed.set(JsonParser.parseString("[{\"name\":\"x\"}, 5, null, {\"name\":\"y\"}]").getAsJsonArray()),
                "set(JsonArray) skips elements that are not objects instead of throwing");
        t.equal(mixed.size(), 2, "set(JsonArray) keeps the objects around the skipped elements");
    }

    private void modelListWithDatabase() throws Exception {
        db.tryExecuteVoid("DROP TABLE IF EXISTS hc_items");
        github.alexozk.database.migration.Migration.migrate(db, Item.class);
        ModelList<Item> list = ModelList.fromArray(new Item[]{item("a", 1), item("b", 2), item("c", 3)});
        list.save();
        t.equal(db.query(Item.class).tryCount(), 3L, "ModelList.save inserts new models");
        t.check(Arrays.stream(list.getIds()).allMatch(id -> id != null && id > 0), "getIds returns the generated ids");
        list.get(1).qty = 20;
        list.save();
        t.equal(db.query(Item.class).where("name", "b").tryFirst().qty, (Integer) 20, "ModelList.save updates saved models");
        t.equal(db.query(Item.class).tryCount(), 3L, "saving again inserts nothing");
        ModelList<Item> fromDb = db.query(Item.class).orderByAsc("id").tryGet();
        t.equal(fromDb.getColumnAsList(String.class, "name"), Arrays.asList("a", "b", "c"), "a list read from the database");
        fromDb.delete();
        t.equal(db.query(Item.class).tryCount(), 0L, "ModelList.delete deletes every model");
    }

    // ------------------------------------------------------------------ 13. never called

    private void neverCalled() throws Exception {
        Item created = new Item();
        created.setDatabase(db);
        Item result = created.create(JsonParser.parseString("{\"name\":\"made\",\"qty\":4,\"secret\":\"no\",\"id\":999}").getAsJsonObject());
        t.check(result == created && created.getId() != null && created.getId() != 999L, "Model.create fills and inserts, with a generated id");
        Item stored = db.query(Item.class).where("name", "made").tryFirst();
        t.check(stored != null && stored.qty == 4 && stored.secret == null, "Model.create skips fill = false columns");
        Item duplicate = new Item();
        duplicate.setDatabase(db);
        t.equal(duplicate.create(JsonParser.parseString("{\"name\":\"made\"}").getAsJsonObject()), null,
                "Model.create returns null when the insert fails (repeated unique value)");
        t.equal(db.query(Item.class).where("name", "made").tryCount(), 1L, "the failed create inserted nothing");

        db.tryExecuteVoid("DROP TABLE IF EXISTS hc_serial");
        github.alexozk.database.migration.Table manual = db.table("hc_serial");
        manual.serial("id").primaryKey();
        manual.string("label", 20);
        t.check(manual.create(), "a table with serial(\"id\").primaryKey() is created");
        db.tryExecuteUpdate("INSERT INTO hc_serial (label) VALUES ('a')");
        db.tryExecuteUpdate("INSERT INTO hc_serial (label) VALUES ('b')");
        t.equal(db.tryExecuteAsJson("SELECT id FROM hc_serial ORDER BY id").toString(), "[{\"id\":1},{\"id\":2}]",
                "the serial primary key numbers the rows");
        db.tryExecuteVoid("DROP TABLE IF EXISTS hc_serial2");
        github.alexozk.database.migration.Table alone = db.table("hc_serial2");
        alone.serial("seq");
        alone.string("label", 20);
        alone.create();
        db.tryExecuteUpdate("INSERT INTO hc_serial2 (label) VALUES ('a')");
        db.tryExecuteUpdate("INSERT INTO hc_serial2 (label) VALUES ('b')");
        t.equal(db.tryExecuteAsJson("SELECT seq FROM hc_serial2 ORDER BY seq").toString(), "[{\"seq\":1},{\"seq\":2}]",
                "serial(\"seq\") alone is numbered by the database, as bigserial is");
        t.check(alone.getCreateQuery().contains("PRIMARY KEY AUTOINCREMENT"), "serial makes an auto-incremented primary key");

        github.alexozk.database.migration.Table moved = db.table("hc_moved");
        moved.bigserial("id");
        moved.string("name", 10);
        MySQL mysql = new MySQL("localhost", 1, "u", "p", "none");
        moved.setDatabase(mysql);
        t.check(moved.getDatabase() == mysql, "Table.setDatabase changes the database");
        String ddl = moved.getCreateQuery();
        t.check(ddl.contains("`hc_moved`") && ddl.contains("`id`") && ddl.contains("`name`") && !ddl.contains("\"")
                && ddl.contains("AUTO_INCREMENT") && !ddl.contains("AUTOINCREMENT") && ddl.contains("BIGINT"),
                "after setDatabase the DDL uses the new dialect for the table and every column | " + ddl);
        github.alexozk.database.migration.Table literal = db.table("hc_literal");
        literal.custom("weird", "CITEXT");
        literal.setDatabase(mysql);
        t.check(literal.getCreateQuery().contains("`weird` CITEXT"), "a type given as text is kept, quoted the new way");

        JsonObject config = new JsonObject();
        config.addProperty("jdbc", SQLite.JDBC);
        config.addProperty("database", ":memory:");
        PoolDynamicDatabase pool = new PoolDynamicDatabase("before", 0, 2, config);
        pool.setName("renamed");
        t.equal(pool.getName(), "renamed", "PoolDynamicDatabase.setName changes the name");
        SynchronizedDatabase pooled = pool.allocateNextDatabase();
        t.check(pooled != null && String.valueOf(pooled.getApplicationName()).startsWith("renamed-"),
                "new pool connections use the new name | " + (pooled == null ? null : pooled.getApplicationName()));
        if (pooled != null) {
            pool.releaseDatabase(pooled);
            pooled.tryDisconnect();
        }

        SQLite first = TestKit.memory();
        SQLite second = TestKit.memory();
        try {
            second.tryExecuteVoid("CREATE TABLE only_second (x INTEGER)");
            java.sql.Connection original = first.getConnection();
            first.setCon(second.getConnection());
            t.check(first.hasTable("only_second"), "Database.setCon makes the database use the given connection");
            first.setCon(original);
            t.check(!first.hasTable("only_second"), "setCon back restores the original connection");
        } finally {
            first.tryDisconnect();
            second.tryDisconnect();
        }

        github.alexozk.database.model.Column qty = Item.class.getField("qty").getAnnotation(github.alexozk.database.model.Column.class);
        t.check(ModelUtil.canUpdate(qty), "ModelUtil.canUpdate is true for an updatable column");
        Item one = item("v", 9);
        t.equal(ModelUtil.getFieldValue(one, Item.class.getField("qty")), 9, "ModelUtil.getFieldValue reads the field");
        t.equal(db.query(Item.class).getClasse(), Item.class, "QueryModel.getClasse returns the model class");
        Dates plain = new Dates();
        plain.id = 1;
        Dates copy = new Dates();
        copy.id = 1;
        int before = plain.hashCode();
        plain.id = 2;
        t.check(plain.hashCode() == before && plain.hashCode() != copy.hashCode() && !plain.equals(copy),
                "Model.hashCode is the identity: stable after edits, different for a copy with the same values");
        Item twin = item("v", 9);
        int serialBefore = one.hashCode();
        one.qty = 10;
        t.check(one.hashCode() == serialBefore && one.hashCode() == twin.hashCode() && !one.equals(twin),
                "ModelSerial.hashCode depends only on the class, and unsaved models are only equal to themselves");
    }
}
