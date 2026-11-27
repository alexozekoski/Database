package github.alexozk.database.model.cast;

import com.google.gson.JsonElement;
import github.alexozk.database.Database;
import github.alexozk.database.model.Model;
import java.lang.reflect.Field;
import java.util.List;

/**
 * Converts one Java field type between SQL values, JSON and the field itself, and gives its column type.
 *
 * <p>Register a custom converter in {@link github.alexozk.database.model.ModelUtil#CASTS}.</p>
 *
 * @author alexo
 */
public interface Cast{

    /**
     * Converts a value read from a result set into the field value.
     *
     * @param model the model being filled
     * @param stack models already resolved
     * @param field the field
     * @param fieldType the field (or element) type
     * @param sqlvalue the JDBC value
     * @return the field value
     * @throws Exception if the value cannot be converted
     */
    public Object sqlToField(Model model, List<Model> stack, Field field, Class fieldType, Object sqlvalue) throws Exception;

    /**
     * Converts a field value into the value bound to a statement.
     *
     * @param model the model
     * @param field the field
     * @param fieldType the field type
     * @param obValue the field value
     * @param where {@code true} when used in a WHERE clause
     * @return the JDBC value
     * @throws Exception if the value cannot be converted
     */
    public Object fieldToSql(Model model, Field field, Class fieldType, Object obValue, boolean where) throws Exception;

    /**
     * Converts an array or list field into the value bound to a statement (JSON text by default).
     *
     * @param model the model
     * @param field the field
     * @param fieldType the element type
     * @param arrayValues the array
     * @param where {@code true} when used in a WHERE clause
     * @return the JDBC value
     * @throws Exception if the value cannot be converted
     */
    public Object fieldArrayToSql(Model model, Field field, Class fieldType, Object arrayValues, boolean where) throws Exception;

    /**
     * Converts a field value to JSON.
     *
     * @param model the model
     * @param field the field
     * @param fieldType the field type
     * @param obValue the field value
     * @return the JSON value
     * @throws Exception if the value cannot be converted
     */
    public JsonElement fieldToJson(Model model, Field field, Class fieldType, Object obValue) throws Exception;

    /**
     * Converts an array field to JSON.
     *
     * @param model the model
     * @param field the field
     * @param fieldType the element type
     * @param arrayValues the array
     * @return the JSON array, or {@code null}
     * @throws Exception if the value cannot be converted
     */
    public JsonElement fieldArrayToJsonArray(Model model, Field field, Class fieldType, Object arrayValues) throws Exception;

    /**
     * Converts a JSON value into the field value.
     *
     * @param model the model, or {@code null}
     * @param stack models already resolved
     * @param field the field
     * @param fieldType the field type
     * @param value the JSON value
     * @return the field value
     * @throws Exception if the value cannot be converted
     */
    public Object jsonToField(Model model, List<Model> stack, Field field, Class fieldType, JsonElement value) throws Exception;

    /**
     * Returns the SQL type of the column for migrations.
     *
     * @param field the field
     * @param fieldType the field (or element) type
     * @param database the database (for the dialect)
     * @return the SQL type
     * @throws Exception if no type can be determined
     */
    public String dataType(Field field, Class fieldType, Database database) throws Exception;

    /**
     * Converts a value read from a result set into an array field.
     *
     * @param model the model being filled
     * @param stack models already resolved
     * @param field the field
     * @param fieldType the element type
     * @param sqlValue the JDBC value
     * @return the array
     * @throws Exception if the value cannot be converted
     */
    public Object sqlToFieldArray(Model model, List<Model> stack, Field field, Class fieldType, Object sqlValue) throws Exception;

    /**
     * Converts a JSON array into an array field.
     *
     * @param model the model, or {@code null}
     * @param stack models already resolved
     * @param field the field
     * @param fieldType the element type
     * @param values the JSON array
     * @return the array
     * @throws Exception if the value cannot be converted
     */
    public Object jsonArrayToFieldArray(Model model, List<Model> stack, Field field, Class fieldType, JsonElement values) throws Exception;

//    public void onCreate(Model model, List<Model> stack, Field field, Class fieldType, T obValue) throws Exception;
//
//    public void onUpdate(Model model, List<Model> stack, Field field, Class fieldType, T obValue) throws Exception;
//
//    public void onDelete(Model model, List<Model> stack, Field field, Class fieldType, T obValue) throws Exception;
//
//    public void onSelect(Model model, List<Model> stack, Field field, Class fieldType, T obValue) throws Exception;
//
//    public void afterSelect(Model model, List<Model> stack, Field field, Class fieldType, T obValue) throws Exception;
//
//    public void afterUpdate(Model model, List<Model> stack, Field field, Class fieldType, T obValue) throws Exception;
//
//    public void afterCreate(Model model, List<Model> stack, Field field, Class fieldType, T obValue) throws Exception;
//
//    public void afterDelete(Model model, List<Model> stack, Field field, Class fieldType, T obValue) throws Exception;
//
//    public void onCreate(Model model, List<Model> stack, Field field, Class fieldType, T[] obValue) throws Exception;
//
//    public void onUpdate(Model model, List<Model> stack, Field field, Class fieldType, T[] obValue) throws Exception;
//
//    public void onDelete(Model model, List<Model> stack, Field field, Class fieldType, T[] obValue) throws Exception;
//
//    public void onSelect(Model model, List<Model> stack, Field field, Class fieldType, T[] obValue) throws Exception;
//
//    public void afterSelect(Model model, List<Model> stack, Field field, Class fieldType, T[] obValue) throws Exception;
//
//    public void afterUpdate(Model model, List<Model> stack, Field field, Class fieldType, T[] obValue) throws Exception;
//
//    public void afterCreate(Model model, List<Model> stack, Field field, Class fieldType, T[] obValue) throws Exception;
//
//    public void afterDelete(Model model, List<Model> stack, Field field, Class fieldType, T[] obValue) throws Exception;;
}
