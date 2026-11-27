package github.alexozk.database.model;

import com.google.gson.JsonObject;

/**
 * Global lifecycle listener of a model class; register it with {@link Model#addListener(Class, ModelListener)}.
 * Extend {@link ModelListenerAdapter} to override only some callbacks.
 *
 * @param <T> the model type
 *
 * @author alexo
 */
public interface ModelListener<T> {

    /**
     * Called before a row is copied into the model.
     *
     * @param model the model
     */
    public void onSelect(T model);

    /**
     * Called after a row was copied into the model.
     *
     * @param model the model
     */
    public void afterSelect(T model);

    /**
     * Called before the INSERT; changes are saved and an exception cancels the insert.
     *
     * @param model the model
     */
    public void onInsert(T model);

    /**
     * Called after the INSERT, with generated keys filled.
     *
     * @param model the model
     */
    public void afterInsert(T model);

    /**
     * Called before the UPDATE.
     *
     * @param model the model
     * @param columns the columns being updated
     */
    public void onUpdate(T model, String[] columns);

    /**
     * Called after the UPDATE.
     *
     * @param model the model
     * @param columns the columns that were updated
     */
    public void afterUpdate(T model, String[] columns);

    /**
     * Called before the DELETE.
     *
     * @param model the model
     */
    public void onDelete(T model);

    /**
     * Called after a row was deleted.
     *
     * @param model the model
     */
    public void afterDelete(T model);

    /**
     * Called before the model is reloaded.
     *
     * @param model the model
     * @param columns the columns being reloaded
     */
    public void onRefresh(T model, String[] columns);

    /**
     * Called after the model was reloaded.
     *
     * @param model the model
     * @param columns the columns that were reloaded
     */
    public void afterRefresh(T model, String[] columns);

    /**
     * Reserved for reporting validation errors; not called by the library.
     *
     * @param model the model
     * @param erros the errors
     * @param type the operation
     */
    public void getErrors(T model, JsonObject erros, String type);
}
