package github.alexozk.database.model;

import com.google.gson.JsonObject;
import github.alexozk.database.Database;
import java.sql.Timestamp;
import java.util.Objects;

/**
 * Model with an auto-generated {@code id} primary key and {@code created}/{@code updated} timestamps that are set
 * automatically on insert and update.
 *
 * <pre>{@code
 * @Table("products")
 * public class Product extends ModelSerial<Product> {
 *     @Column("name")
 *     public String name;
 * }
 * }</pre>
 *
 * @param <T> the concrete model type
 *
 * @author alexo
 */
public class ModelSerial<T extends ModelSerial<T>> extends Model<T> implements Serial<T> {

    /** Generated primary key; filled after insert. */
    @Column(primary = true, value = "id", serial = true, notnull = true, fill = false)
    public Long id;

    /** Creation time, set on insert. */
    @Column(value = "created", fill = false)
    public Timestamp created;

    /** Last update time, set on insert and update. */
    @Column(value = "updated", fill = false)
    public Timestamp updated;

    /** Creates a model bound to {@link Model#DEFAULT_DATABASE}. */
    public ModelSerial() {

    }

    /**
     * Creates a model bound to a database.
     *
     * @param database the database
     */
    public ModelSerial(Database database) {
        super(database);
    }

//    public ModelSerial(Object... values) {
//        super(values);
//    }
    /**
     * Creates a model, fills it from JSON and inserts it.
     *
     * @param values the column values
     */
    public ModelSerial(JsonObject values) {
        super(values);
    }
    

    @Override
    public void executeOnInsert() {
        created = new Timestamp(new java.util.Date().getTime());
        updated = new Timestamp(new java.util.Date().getTime());
        super.executeOnInsert();
    }

    @Override
    public void executeOnUpdate(String[] columns) {
        updated = new Timestamp(new java.util.Date().getTime());
        super.executeOnUpdate(columns);
    }

    /**
     * Returns the next value of the {@code id} sequence without consuming it (PostgreSQL).
     *
     * @return the next id, or {@code null}
     */
    public Long getNextSequecialId() {
        return getDatabase().getNextSequecialId(getClass());
    }

    @Override
    public boolean update(String... columns) {
        if (id == null) {
            return false;
        }
        if (columns != null && columns.length > 0) {
            boolean hasUpdated = false;
            for (String col : columns) {
                if ("updated".equals(col)) {
                    hasUpdated = true;
                    break;
                }
            }
            if (!hasUpdated) {
                String[] newColumns = new String[columns.length + 1];
                System.arraycopy(columns, 0, newColumns, 0, columns.length);
                newColumns[newColumns.length - 1] = "updated";
                columns = newColumns;
            }
        }
        return super.update(columns);
    }

    @Override
    public Long getId() {
        return id;
    }

    @Override
    public void setId(Long id) {
        this.id = id;
    }

    /**
     * Returns whether this model has the given id.
     *
     * @param id the id
     * @return {@code true} if equal
     */
    @Override
    public boolean equals(Long id) {
        return Objects.equals(this.id, id);
    }

    /**
     * Two models are equal when they are the same instance, or have the same class and the same saved id. Models
     * that were not saved yet ({@code id == null}) are only equal to themselves, so a set of new models keeps all of
     * them.
     *
     * @param obj the other object
     * @return {@code true} if both represent the same row
     */
    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        return obj != null && obj.getClass() == getClass() && id != null && id.equals(((ModelSerial) obj).id);
    }

    /**
     * Returns a hash that depends only on the class: it cannot depend on the id, which changes from {@code null} to
     * a value on insert, or on the columns, which change when the model is edited, without losing the model inside
     * a {@code HashSet} or {@code HashMap}.
     *
     * @return the hash code
     */
    @Override
    public int hashCode() {
        return getClass().hashCode();
    }

    /**
     * Compares references only, ignoring the id.
     *
     * @param obj the other object
     * @return {@code true} if it is the same instance
     */
    public boolean equalsMemoryReference(Object obj) {
        return super.equals(obj);
    }

    @Override
    public boolean tryUpdate(String... columns) throws Exception {
        String[] vcols = columns;
        if (columns != null && columns.length > 0) {
            boolean hasUpdateCol = false;
            for (String col : columns) {
                if ("updated".equals(col)) {
                    hasUpdateCol = true;
                    break;
                }
            }
            if (!hasUpdateCol) {
                vcols = new String[columns.length + 1];
                System.arraycopy(columns, 0, vcols, 0, columns.length);
                vcols[columns.length] = "updated";
            }
        }
        return super.tryUpdate(vcols);
    }

}
