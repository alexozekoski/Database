package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.Database;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.Base64;
import java.util.List;

/**
 * Cast for {@code byte}/{@link Byte} fields and binary data: {@code byte[]}, {@code Byte[]} and {@code List<Byte>} are
 * all stored as BLOB/BYTEA and written as Base64 in JSON.
 *
 * @author alexo
 */
public class CastByte extends CastPrimitive {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastByte() {
    }

    @Override
    public Byte sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception {
        if (sqlvalue == null) {
            return null;
        }
        if (Number.class.isInstance(sqlvalue)) {
            return ((Number) sqlvalue).byteValue();
        }
        if (String.class.isInstance(sqlvalue)) {
            return Byte.parseByte((String) sqlvalue);
        }
        return null;
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception {
        return obValue == null ? JsonNull.INSTANCE : new JsonPrimitive((Byte) obValue);
    }

    @Override
    public JsonElement fieldArrayToJsonArray(Model model, Field field, Class fieldType, Object arrayValues) throws Exception {
        return arrayValues == null ? JsonNull.INSTANCE : new JsonPrimitive(Base64.getEncoder().encodeToString(toBytes(arrayValues)));
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception {
        if (value.isJsonNull()) {
            return null;
        }
        try {
            // exact: a fraction or a value outside the range becomes null instead of being truncated or wrapped
            return value.getAsBigDecimal().byteValueExact();
        } catch (Exception ex) {
            LogDatabase.printWarning(ex);
            return null;
        }
    }

    @Override
    public Object jsonArrayToFieldArray(Model model, List<Model> stack, Field field, Class fieldType, JsonElement values) throws Exception {
        if (values.isJsonNull()) {
            return null;
        }
        if (values.isJsonPrimitive() && values.getAsJsonPrimitive().isString()) {
            return fromBytes(Base64.getDecoder().decode(values.getAsString()), fieldType);
        }
        return super.jsonArrayToFieldArray(model, stack, field, fieldType, values);
    }

    @Override
    public Object fieldArrayToSql(Model model, Field field, Class fieldType, Object arrayValues, boolean where) throws Exception {
        return arrayValues == null ? null : toBytes(arrayValues);
    }

    @Override
    public Object sqlToFieldArray(Model model, List<Model> stack, Field field, Class fieldType, Object sqlValue) throws Exception {
        if (sqlValue == null) {
            return null;
        }
        byte[] bytes;
        if (byte[].class.isInstance(sqlValue)) {
            bytes = (byte[]) sqlValue;
        } else if (java.sql.Blob.class.isInstance(sqlValue)) {
            java.sql.Blob blob = (java.sql.Blob) sqlValue;
            bytes = blob.getBytes(1, (int) blob.length());
        } else if (String.class.isInstance(sqlValue)) {
            bytes = ((String) sqlValue).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        } else {
            Byte value = sqlToField(model, stack, field, fieldType, sqlValue);
            if (value == null) {
                return null;
            }
            bytes = new byte[]{value};
        }
        return fromBytes(bytes, fieldType);
    }

//    @Override;
//    public Object castArraySql(Model model, Field field, Class fieldType, Object arrayValues) throws Exception {
//        if (arrayValues == null) {
//            return null;
//        }
//        if (List.class.isAssignableFrom(fieldType)) {
//            List list = (List) arrayValues;
//            byte[] data = new byte[list.size()];
//            for (int i = 0; i < data.length; i++) {
//                data[i] = (byte) list.get(i);
//            }
//            return new SerialBlob(data);
//        }
//        if (byte[].class.isInstance(arrayValues)) {
//            return new SerialBlob((byte[]) arrayValues);
//        } else {
//            Byte[] list = (Byte[]) arrayValues;
//            byte[] data = new byte[list.length];
//            for (int i = 0; i < data.length; i++) {
//                data[i] = list[i];
//            }
//            return new SerialBlob(data);
//        }
//    }
    @Override
    public String dataType(Field field, Class fieldType, Database database) throws Exception {
        if (field.getType().isArray() || List.class.isAssignableFrom(field.getType())) {
            return database.getDialect().byteArray();
        }
        return database.getDialect().smallint();
    }

    /**
     * Returns the bytes of a {@code byte[]}, {@code Byte[]} or other array of numbers (a list arrives as an array).
     *
     * @throws IllegalArgumentException for a {@code null} element, which binary data cannot hold
     * @param array a {@code byte[]}, {@code Byte[]} or {@code List<Byte>}
     * @return the bytes ({@code null} elements become {@code 0})
     */
    private static byte[] toBytes(Object array) {
        if (array instanceof byte[]) {
            return (byte[]) array;
        }
        int length = Array.getLength(array);
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            Object value = Array.get(array, i);
            if (value == null) {
                throw new IllegalArgumentException("Binary data cannot hold a null element (index " + i + ")");
            }
            bytes[i] = ((Number) value).byteValue();
        }
        return bytes;
    }

    /**
     * Returns the bytes in the array type of the field: {@code byte[]} for {@code byte}, {@code Byte[]} for
     * {@link Byte} (also used for {@code List<Byte>}).
     *
     * @param bytes the bytes read from the database
     * @param fieldType {@code byte.class} or {@code Byte.class} (the element type of the field)
     * @return a {@code byte[]} or a {@code Byte[]}
     */
    private static Object fromBytes(byte[] bytes, Class fieldType) {
        if (fieldType != Byte.class) {
            return bytes;
        }
        Byte[] boxed = new Byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            boxed[i] = bytes[i];
        }
        return boxed;
    }
}
