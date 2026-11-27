package github.alexozk.database.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import github.alexozk.database.LogDatabase;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/**
 * List of models returned by {@link github.alexozk.database.query.QueryModel#tryGet()}, with JSON export and batch helpers.
 *
 * @param <T> the model type
 *
 * @author alexo
 */
public class ModelList<T extends Model<T>> extends ArrayList<T> {

    /** Class of the elements, used to create new instances. */
    protected Class<? extends Model<T>> classe;

    /**
     * Creates an empty list.
     *
     * @param classe the model class
     */
    public ModelList(Class<? extends Model<T>> classe) {
        this.classe = classe;
    }
    
    /**
     * Creates an empty list with an initial capacity.
     *
     * @param classe the model class
     * @param initialSize the initial capacity
     */
    public ModelList(Class<? extends Model<T>> classe, int initialSize) {
        super(initialSize);
        this.classe = classe;
    }

    /**
     * Creates a list with the elements of an array.
     *
     * @param array the models
     */
    public ModelList(T[] array) {
        super(array.length);
        this.classe = (Class<? extends Model<T>>) array.getClass().getComponentType();
        for (T item : array) {
            add(item);
        }
    }

    /**
     * Creates a list from an array.
     *
     * @param <M> the model type
     * @param array the models, or {@code null}
     * @return the list, or {@code null}
     */
    public static <M extends Model<M>> ModelList<M> fromArray(M[] array) {
        if (array == null) {
            return null;
        }
        return new ModelList(array);
    }

    /**
     * Converts every model to JSON.
     *
     * @return one JSON object per model
     */
    public JsonArray toJson() {
        return toJson((String[]) null);
    }

    /**
     * Converts every model to JSON with only the listed columns.
     *
     * @param columns the columns to export
     * @return one JSON object per model
     */
    public JsonArray toJson(String... columns) {
        JsonArray array = new JsonArray();
        forEach(iten -> {
            array.add(iten.toJson(columns));
        });
        return array;
    }

    /**
     * Converts every model with {@link Model#toJson(JsonObject)}.
     *
     * @param args passed to each model
     * @return one JSON object per model
     */
    public JsonArray toJson(JsonObject args) {
        JsonArray array = new JsonArray();
        forEach(iten -> {
            array.add(iten.toJson(args));
        });
        return array;
    }

    /**
     * Returns the compact JSON text of the list.
     *
     * @return the JSON text
     */
    public String toJsonString() {
        return toJsonString(false);
    }

    /**
     * Returns the JSON text of the list.
     *
     * @param formated {@code true} to pretty-print
     * @return the JSON text
     */
    public String toJsonString(boolean formated) {
        if (formated) {
            Gson gson = new GsonBuilder()
                    .setPrettyPrinting()
                    .serializeNulls()
                    .create();
            return gson.toJson(toJson());
        } else {
            return toJson().toString();
        }
    }

    /**
     * Returns the elements in an array of the model type.
     *
     * @return the array
     */
    @Override
    public T[] toArray() {
        return toArray((T[]) Array.newInstance(classe, size()));
    }

    /**
     * Returns the value of one column for every model.
     *
     * @param <A> the value type
     * @param type the value class
     * @param name the column name
     * @return the values, or {@code null} on error or when the model has no such column
     */
    public <A> A[] getColumn(Class<A> type, String name) {
        try {
            Field field = ModelUtil.getColumn(classe, name);
            if (field == null) {
                return null;
            }
            Object a = Array.newInstance(type, size());
            for (int i = 0; i < size(); i++) {
                Array.set(a, i, ModelUtil.getObject(get(i), field));
            }
            return (A[]) a;
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return null;
    }

    /**
     * Returns the value of one column for every model.
     *
     * @param <A> the value type
     * @param type the value class
     * @param name the column name
     * @return the values, or {@code null} on error, when the model has no such column or when its values are not of
     * the requested type
     */
    public <A> List<A> getColumnAsList(Class<A> type, String name) {
        try {
            Field field = ModelUtil.getColumn(classe, name);
            if (field == null) {
                return null;
            }
            Class<?> boxed = java.lang.invoke.MethodType.methodType(type).wrap().returnType();
            List<A> list = new ArrayList(size());
            for (int i = 0; i < size(); i++) {
                Object value = ModelUtil.getObject(get(i), field);
                if (value != null && !boxed.isInstance(value)) {
                    return null; // the values are not of the requested type, as getColumn reports
                }
                list.add((A) value);
            }
            return list;
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return null;
    }

    /**
     * Returns the {@code id} column of every model.
     *
     * @return the ids
     */
    public Long[] getIds() {
        return getColumn(Long.class, "id");
    }

    /** Saves every model (update, or insert when nothing was updated). */
    public void save() {
        forEach(iten -> {
            iten.save();
        });
    }

    /** Deletes every model. */
    public void delete() {
        forEach(iten -> {
            iten.delete();
        });
    }

    /**
     * Appends one new model per JSON object, filled with {@link Model#set(JsonObject)}; elements that are not
     * objects are skipped.
     *
     * @param json the objects
     */
    public void set(JsonArray json) {
        for (int i = 0; i < json.size(); i++) {
            if (json.get(i) != null && json.get(i).isJsonObject()) {
                JsonObject ob = json.get(i).getAsJsonObject();
                T no = (T) Model.newInstance(classe);
                no.set(ob);
                add(no);
            }
        }
    }
    /**
     * Appends one new model per JSON object; elements that are not objects are skipped.
     *
     * @param json the objects
     * @param force {@code true} to also fill columns declared with {@code fill = false}
     */
    public void set(JsonArray json, boolean force) {
        for (int i = 0; i < json.size(); i++) {
            if (json.get(i) != null && json.get(i).isJsonObject()) {
                JsonObject ob = json.get(i).getAsJsonObject();
                T no = (T) Model.newInstance(classe);
                no.set(ob, force);
                add(no);
            }
        }
    }

}
