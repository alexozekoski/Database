package github.alexozk.database.model;

import com.google.gson.JsonObject;

/**
 * {@link ModelListener} with empty callbacks; override only the ones you need.
 *
 * @param <T> the model type
 *
 * @author alexo
 */
public class ModelListenerAdapter<T> implements ModelListener<T> {

    /**
     * Creates a listener whose methods do nothing until they are overridden.
     */
    public ModelListenerAdapter() {
    }

    @Override
    public void onInsert(T model) {

    }

    @Override
    public void onUpdate(T model, String[] columns) {

    }

    @Override
    public void onDelete(T model) {

    }

    @Override
    public void onSelect(T model) {

    }

    @Override
    public void afterSelect(T model) {

    }

    @Override
    public void afterUpdate(T model, String[] columns) {

    }

    @Override
    public void afterInsert(T model) {

    }

    @Override
    public void afterDelete(T model) {

    }

    @Override
    public void getErrors(T model, JsonObject erros, String type) {

    }

    @Override
    public void onRefresh(T model, String[] columns) {

    }

    @Override
    public void afterRefresh(T model, String[] columns) {

    }

}
