package github.alexozk.database.model;

/**
 * Model identified by a {@code Long id}; used for foreign keys and nested models.
 *
 * @param <T> the model type
 *
 * @author alexo
 */
public interface Serial<T extends Model> {

    /**
     * Returns the id.
     *
     * @return the id, or {@code null} before insert
     */
    public Long getId();

    /**
     * Sets the id.
     *
     * @param id the id
     */
    public void setId(Long id);
    
//    public T get(Long id);;
    
    /**
     * Returns whether the model has the given id.
     *
     * @param id the id
     * @return {@code true} if equal
     */
    public boolean equals(Long id);

}
