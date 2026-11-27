package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import github.alexozk.database.Database;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Refuses {@link java.sql.Blob} fields. A {@code Blob} is a handle to data inside the database: drivers create and
 * read it differently (PostgreSQL treats it as a large-object id, SQLite and MySQL return {@code byte[]}), so a model
 * field of that type cannot be saved and read back the same way on every database. Binary data is declared as
 * {@code byte[]} (or {@code Byte[]}/{@code List<Byte>}), which {@link CastByte} stores as BLOB/BYTEA everywhere.
 *
 * <p>Every method throws {@link IllegalArgumentException}, so a model with a {@code Blob} field fails at migration,
 * insert, select and JSON conversion with the same message instead of losing the data silently.</p>
 *
 * @author alexo
 */
public class CastBlob implements Cast {

    /**
     * Creates the converter; models use it through {@link CastUtil} and the field type.
     */
    public CastBlob() {
    }

    /** The message of every refusal. */
    public static final String MESSAGE = "java.sql.Blob fields are not supported: declare binary data as byte[]";

    /**
     * The error raised for any use of a {@code java.sql.Blob} field, naming the field.
     *
     * @param field the {@code Blob} field
     * @return the exception to throw
     */
    private static IllegalArgumentException refuse(Field field) {
        return new IllegalArgumentException(field == null ? MESSAGE : MESSAGE + " (" + field.getDeclaringClass().getName()
                + "." + field.getName() + ")");
    }

    @Override
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) {
        throw refuse(field);
    }

    @Override
    public Object fieldToSql(Model model, Field field, Class fieldType, Object obValue, boolean where) {
        throw refuse(field);
    }

    @Override
    public Object fieldArrayToSql(Model model, Field field, Class fieldType, Object arrayValues, boolean where) {
        throw refuse(field);
    }

    @Override
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) {
        throw refuse(field);
    }

    @Override
    public JsonElement fieldArrayToJsonArray(Model model, Field field, Class fieldType, Object arrayValues) {
        throw refuse(field);
    }

    @Override
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) {
        throw refuse(field);
    }

    @Override
    public String dataType(Field field, Class fieldType, Database database) {
        throw refuse(field);
    }

    @Override
    public Object sqlToFieldArray(Model model, List<Model> stack, Field field, Class fieldType, Object sqlValue) {
        throw refuse(field);
    }

    @Override
    public Object jsonArrayToFieldArray(Model model, List<Model> stack, Field field, Class fieldType, JsonElement values) {
        throw refuse(field);
    }
}
