package github.alexozk.database.validation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * One validation error: a code, a message and optional extra data ({@code meta}).
 *
 * @author alexo
 */
public class Invalid {

    /** Text shorter than the minimum length. */
    public static final int CODE_MIN_LENGTH = 14;

    /** Text longer than the maximum length. */
    public static final int CODE_MAX_LENGTH = 15;

    /** Number below the minimum. */
    public static final int CODE_MIN_VALUE = 10;

    /** Number above the maximum. */
    public static final int CODE_MAX_VALUE = 11;

    /** Value rejected by a rule (regular expression, boolean or custom rule). */
    public static final int CODE_INVALID_VALUE = 12;

    /** Value outside the list of accepted values. */
    public static final int CODE_NOT_EXISTS = 13;

    /** Required ({@code notnull}) value is missing. */
    public static final int CODE_REQUIRED = 1;

    /** Text longer than the column {@code varchar}. */
    public static final int CODE_MAX_STRING = 2;

    /** Value already used by another row ({@code unique}). */
    public static final int CODE_UNIQUE = 3;

    /** Referenced row does not exist. */
    public static final int CODE_FOREIGN_KEY = 4;

    /** Shared {@link #CODE_REQUIRED} error. */
    public static Invalid NOTNULL = new Invalid(CODE_REQUIRED, "Required");

    /** Shared {@link #CODE_MAX_STRING} error. */
    public static Invalid MAX_STRING = new Invalid(CODE_MAX_STRING, "Max length");

    /** Shared {@link #CODE_UNIQUE} error. */
    public static Invalid UNIQUE = new Invalid(CODE_UNIQUE, "Already exists");

    /** Shared {@link #CODE_FOREIGN_KEY} error. */
    public static Invalid FOREIGN_KEY = new Invalid(CODE_FOREIGN_KEY, "Not exists in table");

    /** Shared {@link #CODE_INVALID_VALUE} error. */
    public static Invalid INVALID_VALUE = new Invalid(CODE_INVALID_VALUE, "Invalid value");

    /** Shared {@link #CODE_NOT_EXISTS} error. */
    public static Invalid NOT_EXISTS = new Invalid(CODE_NOT_EXISTS, "Value not exists");

    /** Error code, one of the {@code CODE_*} constants. */
    private int code;
    /** Human-readable message. */
    private String message;
    /** Extra data about the error, such as the limit that was exceeded, or {@code null}. */
    private JsonElement meta;

    /**
     * Creates an error.
     *
     * @param code the error code
     * @param message the message
     */
    public Invalid(int code, String message) {
        this(code, message, null);
    }

    /**
     * Creates an error with extra data.
     *
     * @param code the error code
     * @param message the message
     * @param meta extra data, or {@code null}
     */
    public Invalid(int code, String message, JsonElement meta) {
        this.code = code;
        this.message = message;
        this.meta = meta;
    }

    /**
     * Returns the error code.
     *
     * @return the code
     */
    public int getCode() {
        return code;
    }

    /**
     * Sets the error code.
     *
     * @param code the code
     */
    public void setCode(int code) {
        this.code = code;
    }

    /**
     * Returns the message.
     *
     * @return the message
     */
    public String getMessage() {
        return message;
    }

    /**
     * Sets the message.
     *
     * @param message the message
     */
    public void setMessage(String message) {
        this.message = message;
    }

    /**
     * Returns the extra data.
     *
     * @return the data, or {@code null}
     */
    public JsonElement getMeta() {
        return meta;
    }

    /**
     * Sets the extra data.
     *
     * @param meta the data
     */
    public void setMeta(JsonElement meta) {
        this.meta = meta;
    }

    /**
     * Converts the error to {@code {"message", "meta", "code"}} (null fields omitted).
     *
     * @return the JSON object
     */
    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        if (message != null) {
            json.addProperty("message", message);
        }
        if (meta != null) {
            json.add("meta", meta);
        }
        json.addProperty("code", code);

        return json;
    }
}
