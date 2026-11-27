package github.alexozk.database.validation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.ModelUtil;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Runs the {@link Validation} rules of a model and collects {@link Invalid} errors.
 *
 * <pre>{@code
 * JsonObject errors = user.validate();          // null when valid
 * // {"age":[{"message":"Min value 18","meta":18,"code":10}]}
 * }</pre>
 *
 * @author alexo
 */
public class Validator {

    /**
     * Rules applied to every column: annotations of {@link github.alexozk.database.model.Column}, strings,
     * numbers, booleans and custom rules. Add a rule here to apply it globally.
     */
    public static final List<Validation> VALIDATIONS = new ArrayList();

    static {
        VALIDATIONS.add(new ColumnValidation());
        VALIDATIONS.add(new StringValidation());
        VALIDATIONS.add(new PrimitiveValidation());
        VALIDATIONS.add(new BooleanValidation());
        VALIDATIONS.add(new CustomValidation());
    }

    /**
     * Validates a model.
     *
     * @param model the model
     * @param columns the columns by JSON name ({@code "field.sub"} for nested models), or none for all
     * @return {@code null} when valid, otherwise {@code {"column": [errors]}}
     */
    public static JsonObject validate(Model model, String... columns) {
        Field[] fields = ModelUtil.getValidateColumns(model.getClass());
        JsonObject validation = new JsonObject();
        Validator validator = new Validator(model);
        List<String> list = columns == null || columns.length == 0 ? null : Arrays.asList(columns);
        for (Field field : fields) {
            Column column = field.getAnnotation(Column.class);
            String key = column.name().isEmpty() ? column.value() : column.name();
            if (list == null || list.contains(key)) {
                if (column.validate()) {
                    validator.getInvalids().clear();
                    validator.setField(field);
                    validator.setColumn(column);

                    if (!validator.validate()) {
                        validation.add(key, validator.toJson());
                        continue;
                    }
                    if (Model.class.isAssignableFrom(field.getType())) {
                        Model subModel = (Model) ModelUtil.getObject(model, field);
                        if (subModel != null) {
                            List<String> subList = null;
                            if (list != null) {
                                subList = new ArrayList<>(list.size());
                                for (String klist : list) {
                                    String nk = key + ".";
                                    if (klist.startsWith(nk)) {
                                        String r = klist.replace(nk, "");
                                        subList.add(r);
                                    }
                                }
                            }
                            JsonObject valSubmodel = subModel.validate(subList != null ? subList.toArray(new String[subList.size()]) : null);
                            if (valSubmodel != null) {
                                validation.add(key, valSubmodel);
                            }
                        }
                    }
                }
            }
        }
        return validation.keySet().isEmpty() ? null : validation;
    }

    /** Errors found for the current field. */
    private List<Invalid> invalids = new ArrayList<>();

    /** Field being validated. */
    private Field field = null;

    /** Model being validated. */
    private Model model;

    /** Annotation of the column being validated. */
    private Column column = null;

    /**
     * Creates a validator for a model.
     *
     * @param model the model
     */
    public Validator(Model model) {
        this.model = model;
    }

    /**
     * Returns the errors of the current column.
     *
     * @return the errors
     */
    public List<Invalid> getInvalids() {
        return invalids;
    }

    /**
     * Replaces the errors of the current column.
     *
     * @param invalids the errors
     */
    public void setInvalids(List<Invalid> invalids) {
        this.invalids = invalids;
    }

    /**
     * Adds an error to the current column.
     *
     * @param code the error code (see the {@code CODE_*} constants of {@link Invalid})
     * @param message the message
     */
    public void addInvalid(int code, String message) {
        addInvalid(code, message, null);
    }

    /**
     * Adds an error to the current column.
     *
     * @param invalid the error
     */
    public void addInvalid(Invalid invalid) {
        this.invalids.add(invalid);
    }

    /**
     * Adds an error with extra data to the current column.
     *
     * @param code the error code
     * @param message the message
     * @param extra extra data exported as {@code meta}
     */
    public void addInvalid(int code, String message, JsonElement extra) {
        invalids.add(new Invalid(code, message, extra));
    }

    /**
     * Applies every rule and {@link Model#onValidateColumn(Column, Object, Validator)} to the current column.
     *
     * @return {@code true} when the column has no errors
     */
    public boolean validate() {
        try {
            Object value = field.get(model);

            if (value != null && (value.getClass().isArray() || List.class.isInstance(value))) {
                if (value.getClass().isArray()) {
                    int length = Array.getLength(value);
                    for (int i = 0; i < length; i++) {
                        Object valueUni = Array.get(value, i);
                        for (Validation validation : VALIDATIONS) {
                            validation.valid(model, field, column, valueUni, this);
                        }
                    }
                } else {
                    List values = (List) value;
                    for (Object valueUni : values) {
                        for (Validation validation : VALIDATIONS) {
                            validation.valid(model, field, column, valueUni, this);
                        }
                    }
                }
            } else {
                for (Validation validation : VALIDATIONS) {
                    validation.valid(model, field, column, value, this);
                }
            }
            model.onValidateColumn(getColumn(), value, this);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return invalids.isEmpty();
    }

    /**
     * Converts the errors of the current column to JSON.
     *
     * @return one object per error
     */
    public JsonArray toJson() {
        JsonArray json = new JsonArray();
        for (Invalid invalid : invalids) {
            json.add(invalid.toJson());
        }
        return json;
    }

    /**
     * Returns the field being validated.
     *
     * @return the field
     */
    public Field getField() {
        return field;
    }

    /**
     * Sets the field being validated.
     *
     * @param field the field
     */
    public void setField(Field field) {
        this.field = field;
    }

    /**
     * Returns the model being validated.
     *
     * @return the model
     */
    public Model getModel() {
        return model;
    }

    /**
     * Sets the model being validated.
     *
     * @param model the model
     */
    public void setModel(Model model) {
        this.model = model;
    }

    /**
     * Returns the column annotation being validated.
     *
     * @return the annotation
     */
    public Column getColumn() {
        return column;
    }

    /**
     * Sets the column annotation being validated.
     *
     * @param column the annotation
     */
    public void setColumn(Column column) {
        this.column = column;
    }
}
