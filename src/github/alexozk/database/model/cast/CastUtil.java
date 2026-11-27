package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.LogDatabase;
import java.sql.Time;
import java.sql.Timestamp;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.TimeZone;

/**
 * Date, time and JSON conversions shared by the casts.
 *
 * @author alexo
 */
public class CastUtil {

    /**
     * Most levels of models inside models that {@code toJson} writes; deeper models throw
     * {@link IllegalArgumentException} instead of overflowing the Java stack.
     */
    public static final int MAX_MODEL_DEPTH = 255;

    /**
     * Parses JSON text read from the database. The nesting limit is high enough for anything the library writes
     * ({@link #MAX_MODEL_DEPTH} levels of models, arrays included), unlike Gson's default of 255, which would make
     * deeply nested values come back empty.
     *
     * @param text the JSON text
     * @return the JSON value
     * @throws com.google.gson.JsonParseException if the text is not JSON
     */
    public static JsonElement parseStored(String text) {
        com.google.gson.stream.JsonReader reader = new com.google.gson.stream.JsonReader(new java.io.StringReader(text));
        reader.setNestingLimit(MAX_MODEL_DEPTH * 2 + 64);
        return com.google.gson.JsonParser.parseReader(reader);
    }

    /**
     * Not meant to be created: every method is static.
     */
    public CastUtil() {
    }

    /** Date format used in JSON: {@value}. */
    public static final String DATE_JSON = "yyyy-MM-dd'T'HH:mm:ss.SSS";
    /** Date format used when SQL dates arrive as text: {@value}. */
    public static final String DATE_SQL = "yyyy-MM-dd HH:mm:ss.SSS";
    /** Time format used in JSON: {@value}. */
    public static final String TIME_JSON = "HH:mm:ss";
    /** Shorter time format also accepted when reading JSON: {@value}. */
    public static final String TIME_JSON_SHORT = "HH:mm";

    /** Text formats accepted for dates, tried in order; parsing is strict (no rollover of impossible dates). */
    private static final String[] FORMATS = {
        "yyyy-MM-dd'T'HH:mm:ss.SSSX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
        "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "yyyy-MM-dd'T'HH:mm:ssX",
        "yyyy-MM-dd'T'HH:mm:ssZ",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd'T'HH:mm",
        "yyyy-MM-dd HH:mm:ss.SSS",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy-MM-dd",
        "dd/MM/yyyy",
        "MM/dd/yyyy",
        "yyyy/MM/dd"
    };

    /**
     * Converts a JDBC value to JSON: numbers and booleans stay primitives, everything else becomes text.
     *
     * @param sqlObject the value
     * @return the JSON value ({@code JsonNull} for {@code null})
     */
    public static JsonElement sqlToJson(Object sqlObject) {
        if (sqlObject == null) {
            return JsonNull.INSTANCE;
        }
        if (Number.class.isInstance(sqlObject)) {
            return new JsonPrimitive((Number) sqlObject);
        }
        if (Boolean.class.isInstance(sqlObject)) {
            return new JsonPrimitive((Boolean) sqlObject);
        }
        return new JsonPrimitive(sqlObject.toString());

    }

    /**
     * Creates a {@link Date} from epoch milliseconds.
     *
     * @param time the milliseconds
     * @return the date
     */
    public static Date timeToDateUtil(long time) {
        time -= TimeZone.getDefault().getOffset(time);
        return new Date(time);
    }

    /**
     * Creates a {@link java.sql.Date} from epoch milliseconds.
     *
     * @param time the milliseconds
     * @return the date
     */
    public static java.sql.Date timeToDate(long time) {
        time -= TimeZone.getDefault().getOffset(time);
        return new java.sql.Date(time);
    }

    /**
     * Parses a date in any of the supported formats (ISO-8601 variants, {@code yyyy-MM-dd}, {@code dd/MM/yyyy}...).
     *
     * @param jsonDate the text
     * @return the date, or {@code null} when no format matches or the date is outside the years 1 to 9999
     */
    public static Date stringToDateUtil(String jsonDate) {
        if (jsonDate == null) {
            return null;
        }
        String text = jsonDate.trim();
        for (String format : FORMATS) {
            Date parsed = parseStrict(format, text);
            if (parsed != null) {
                if (parsed.getTime() < FIRST_DATE || parsed.getTime() > LAST_DATE) {
                    break; // outside the years 1 to 9999, which every database stores
                }
                return parsed;
            }
        }
        LogDatabase.printWarning(new Exception("Failed parse data " + jsonDate));
        return null;
    }

    /**
     * Parses the whole text with a format, refusing impossible dates ({@code 2024-02-30}, {@code 25:00}) and trailing
     * text instead of rolling them over like a lenient {@link SimpleDateFormat}.
     *
     * @param format a {@link SimpleDateFormat} pattern
     * @param text the text to read
     * @return the date, or {@code null} when the text does not follow the pattern exactly
     */
    private static Date parseStrict(String format, String text) {
        SimpleDateFormat sdf = new SimpleDateFormat(format);
        sdf.setLenient(false);
        java.text.ParsePosition position = new java.text.ParsePosition(0);
        Date parsed = sdf.parse(text, position);
        return parsed != null && position.getIndex() == text.length() ? parsed : null;
    }

    /**
     * Converts a JSON number (epoch milliseconds) or string into a {@link Date}.
     *
     * @param json the value
     * @return the date, or {@code null} for JSON null or text that is not a date
     */
    public static Date jsonDateUtil(JsonElement json) {
        if (json == null || json.isJsonNull()) {
            return null;
        }
        if (json.getAsJsonPrimitive().isNumber()) {
            Long time = epoch(json);
            return time == null ? null : new Date(time);
        }
        return stringToDateUtil(json.getAsString());
    }

    /** Epoch milliseconds of 0001-01-01T00:00:00Z, the earliest date accepted from JSON. */
    private static final long FIRST_DATE = -62_135_596_800_000L;

    /** Epoch milliseconds of 9999-12-31T23:59:59.999Z, the latest date accepted from JSON. */
    private static final long LAST_DATE = 253_402_300_799_999L;

    /**
     * Epoch milliseconds given as a JSON number, accepted only for whole numbers between the years 1 and 9999: a date
     * outside them cannot be stored by every database (PostgreSQL and MySQL refuse it with an error).
     *
     * @param json a JSON number
     * @return the milliseconds, or {@code null} when not a whole number or out of range
     */
    private static Long epoch(JsonElement json) {
        try {
            long time = new java.math.BigDecimal(json.getAsString()).longValueExact();
            return time >= FIRST_DATE && time <= LAST_DATE ? time : null;
        } catch (ArithmeticException | NumberFormatException invalid) {
            return null;
        }
    }

    /**
     * Converts a JSON number or string into a {@link java.sql.Date}.
     *
     * @param json the value
     * @return the date, or {@code null}
     */
    public static java.sql.Date jsonDate(JsonElement json) {
        if (json == null || json.isJsonNull()) {
            return null;
        }
        if (json.getAsJsonPrimitive().isNumber()) {
            Long time = epoch(json);
            return time == null ? null : new java.sql.Date(time);
        }
        Date parsed = stringToDateUtil(json.getAsString());
        return parsed == null ? null : new java.sql.Date(parsed.getTime());
    }

    /**
     * Converts a JSON number or string into a {@link Timestamp}.
     *
     * @param json the value
     * @return the timestamp, or {@code null}
     */
    public static Timestamp jsonTimestamp(JsonElement json) {
        if (json == null || json.isJsonNull()) {
            return null;
        }
        if (json.getAsJsonPrimitive().isNumber()) {
            Long time = epoch(json);
            return time == null ? null : new Timestamp(time);
        }
        Date parsed = stringToDateUtil(json.getAsString());
        return parsed == null ? null : new Timestamp(parsed.getTime());
    }

    /**
     * Parses a timestamp in any of the supported formats.
     *
     * @param date the text
     * @return the timestamp, or {@code null} when no format matches
     */
    public static Timestamp stringTimestamp(String date) {
        Date parsed = stringToDateUtil(date);
        return parsed == null ? null : new Timestamp(parsed.getTime());
    }

    /**
     * Converts a JSON number or string ({@code HH:mm:ss}, {@code HH:mm} or a full date) into a {@link Time}.
     *
     * @param json the value
     * @return the time, or {@code null} for JSON null or text that is not a time
     * @throws ParseException never; kept for source compatibility
     */
    public static Time jsonTime(JsonElement json) throws ParseException {
        if (json == null || json.isJsonNull()) {
            return null;
        }
        if (json.getAsJsonPrimitive().isNumber()) {
            return new Time(json.getAsLong());
        }
        String jsonTime = json.getAsString().trim();
        Date parsed = jsonTime.length() == 5 ? parseStrict(TIME_JSON_SHORT, jsonTime)
                : jsonTime.length() == 8 ? parseStrict(TIME_JSON, jsonTime) : stringToDateUtil(jsonTime);
        if (parsed == null) {
            LogDatabase.printWarning(new ParseException("Invalid time: " + jsonTime, 0));
            return null;
        }
        return new Time(parsed.getTime());
    }

    /**
     * Formats a time as {@value #TIME_JSON}.
     *
     * @param time the time
     * @return the JSON string, or {@code JsonNull}
     */
    public static JsonElement toJsonTime(Time time) {
        if (time == null) {
            return JsonNull.INSTANCE;
        }
        return new JsonPrimitive(new SimpleDateFormat(TIME_JSON).format(time));
    }

    /**
     * Formats a date as {@value #DATE_JSON}.
     *
     * @param date the date
     * @return the JSON string, or {@code JsonNull}
     */
    public static JsonElement toJson(Date date) {
        if (date == null) {
            return JsonNull.INSTANCE;
        }
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS");
        return new JsonPrimitive(sdf.format(date));
    }

    /**
     * Converts a JDBC value (date, text or epoch number) into a {@link Date}.
     *
     * @param sqlvalue the value
     * @return the date, or {@code null}
     * @throws ParseException if the text cannot be parsed
     */
    public static Date toDateUtil(Object sqlvalue) throws ParseException {
        if (sqlvalue == null) {
            return null;
        }
        if (Date.class.isInstance(sqlvalue)) {
            return (Date) sqlvalue;
        }
        if (String.class.isInstance(sqlvalue)) {
            return new Date(parseSqlText((String) sqlvalue).getTime());
        }
        if (Number.class.isInstance(sqlvalue)) {
            return new Date(((Number) sqlvalue).longValue());
        }
        return null;
    }

    /**
     * Converts a JDBC value (date, text or epoch number) into a {@link java.sql.Date}.
     *
     * @param sqlvalue the value
     * @return the date, or {@code null}
     * @throws ParseException if the text cannot be parsed
     */
    public static java.sql.Date toDate(Object sqlvalue) throws ParseException {
        if (sqlvalue == null) {
            return null;
        }
        if (java.sql.Date.class.isInstance(sqlvalue)) {
            return (java.sql.Date) sqlvalue;
        }
        if (Date.class.isInstance(sqlvalue)) {
            return new java.sql.Date(((Date) sqlvalue).getTime());
        }
        if (String.class.isInstance(sqlvalue)) {
            return new java.sql.Date(parseSqlText((String) sqlvalue).getTime());
        }
        if (Number.class.isInstance(sqlvalue)) {
            return new java.sql.Date(((Number) sqlvalue).longValue());
        }
        return null;
    }

    /**
     * Converts a JDBC value (timestamp, date, text or epoch number) into a {@link Timestamp}.
     *
     * @param sqlvalue the value
     * @return the timestamp, or {@code null}
     * @throws ParseException if the text cannot be parsed
     */
    public static Timestamp toTimestamp(Object sqlvalue) throws ParseException {
        if (sqlvalue == null) {
            return null;
        }
        if (Timestamp.class.isInstance(sqlvalue)) {
            return (Timestamp) sqlvalue;
        }
        if (String.class.isInstance(sqlvalue)) {
            return parseSqlText((String) sqlvalue);
        }
        if (Number.class.isInstance(sqlvalue)) {
            return new Timestamp(((Number) sqlvalue).longValue());
        }
        if (Date.class.isInstance(sqlvalue)) {
            return new Timestamp(((Date) sqlvalue).getTime());
        }
        return null;
    }

    /**
     * Converts a JDBC value (time, date, text or epoch number) into a {@link Time}.
     *
     * @param sqlvalue the value
     * @return the time, or {@code null}
     * @throws ParseException if the text cannot be parsed
     */
    public static Time toTime(Object sqlvalue) throws ParseException {
        if (sqlvalue == null) {
            return null;
        }
        if (Time.class.isInstance(sqlvalue)) {
            return (Time) sqlvalue;
        }
        if (Date.class.isInstance(sqlvalue)) {
            return new Time(((Date) sqlvalue).getTime());
        }
        if (String.class.isInstance(sqlvalue)) {
            String text = ((String) sqlvalue).trim();
            for (String format : TIME_SQL) {
                Date parsed = parseStrict(format, text);
                if (parsed != null) {
                    return new Time(parsed.getTime());
                }
            }
            return new Time(parseSqlText(text).getTime());
        }
        if (Number.class.isInstance(sqlvalue)) {
            return new Time(((Number) sqlvalue).longValue());
        }
        return null;
    }

    /** Times as databases write them ({@code CURRENT_TIME} in SQLite gives {@code HH:mm:ss}). */
    private static final String[] TIME_SQL = {"HH:mm:ss.SSS", "HH:mm:ss", "HH:mm"};

    /** A date and time with a fraction of 1 to 9 digits and no zone, as {@link Timestamp#toString()} writes it. */
    private static final java.util.regex.Pattern FRACTION
            = java.util.regex.Pattern.compile("(\\d{4}-\\d{2}-\\d{2})([ T])(\\d{2}:\\d{2}:\\d{2})\\.(\\d{1,9})");

    /**
     * Reads a date that a database returned as text: every format of {@link #stringToDateUtil(String)}, such as
     * {@code yyyy-MM-dd HH:mm:ss} and {@code yyyy-MM-dd} (SQLite's {@code CURRENT_TIMESTAMP} and
     * {@code CURRENT_DATE}), and fractions of any length ({@code 10:15:30.5} is half a second). Text without a zone is
     * read in the local time zone.
     *
     * @throws ParseException when the text is not a date
     * @param sqlText the text returned by the database
     * @return the date and time
     */
    private static Timestamp parseSqlText(String sqlText) throws ParseException {
        String text = sqlText.trim();
        java.util.regex.Matcher fraction = FRACTION.matcher(text);
        if (fraction.matches()) {
            Date base = parseStrict("yyyy-MM-dd'" + fraction.group(2) + "'HH:mm:ss", fraction.group(1) + fraction.group(2)
                    + fraction.group(3));
            if (base != null) {
                Timestamp stamp = new Timestamp(base.getTime());
                stamp.setNanos(Integer.parseInt((fraction.group(4) + "00000000").substring(0, 9)));
                return stamp;
            }
        }
        for (String format : FORMATS) {
            Date parsed = parseStrict(format, text);
            if (parsed != null) {
                return new Timestamp(parsed.getTime());
            }
        }
        throw new ParseException("Unparseable date: \"" + sqlText + "\"", 0);
    }

}
