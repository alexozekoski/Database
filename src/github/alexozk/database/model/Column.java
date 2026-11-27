package github.alexozk.database.model;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Maps a public field of a {@link Model} to a column.
 *
 * <pre>{@code
 * @Column(value = "email", notnull = true, unique = true, varchar = 120, index = true)
 * public String email;
 *
 * @Column(value = "password_hash", json = false)   // never exported to JSON
 * public String passwordHash;
 * }</pre>
 *
 * @author alexozekoski
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface Column {

    /**
     * Column name in the database.
     *
     * @return the column name
     */
    public String value() default "";

    /**
     * Property name used in JSON; defaults to {@link #value()}.
     *
     * @return the JSON name
     */
    public String name() default "";

    /**
     * Previous column name: the migration renames it to {@link #value()} and keeps the data.
     *
     * @return the old name
     */
    public String oldValue() default "";

    /**
     * Whether the column is (part of) the primary key used by update, delete and refresh.
     *
     * @return the flag
     */
    public boolean primary() default false;

    /**
     * Whether the column is {@code NOT NULL}; also checked by validation.
     *
     * @return the flag
     */
    public boolean notnull() default false;

    /**
     * Whether UPDATE writes the column.
     *
     * @return the flag
     */
    public boolean update() default true;

    /**
     * Whether INSERT writes the column.
     *
     * @return the flag
     */
    public boolean insert() default true;

    /**
     * Whether SELECT reads the column (and JSON queries may filter by it).
     *
     * @return the flag
     */
    public boolean select() default true;

    /**
     * Whether {@link Model#set(com.google.gson.JsonObject)} fills the column from JSON.
     *
     * @return the flag
     */
    public boolean fill() default true;

    /**
     * Whether {@link Model#toJson()} exports the column.
     *
     * @return the flag
     */
    public boolean json() default true;

    /**
     * Whether migrations create and manage the column.
     *
     * @return the flag
     */
    public boolean migration() default true;

    /**
     * Explicit SQL type used by migrations instead of the one derived from the field type.
     *
     * @return the SQL type
     */
    public String type() default "";

    /**
     * Whether the column is {@code UNIQUE}; validation checks it against the database.
     *
     * @return the flag
     */
    public boolean unique() default false;

    /**
     * Referenced table of a foreign key (use with {@link #key()}).
     *
     * @return the table name
     */
    public String foreign() default "";

    /**
     * Referenced column of a foreign key (use with {@link #foreign()}).
     *
     * @return the column name
     */
    public String key() default "";

    /**
     * Referenced model of a foreign key (its {@code id} column).
     *
     * @return the model class
     */
    public Class<? extends Serial> foreignKey() default Serial.class;

    /**
     * DEFAULT expression written by migrations. When the field is {@code null}, {@code insert()} leaves the column out
     * so the database applies the default (call {@code refresh()} to read it back on databases without
     * {@code RETURNING}, such as SQLite).
     *
     * @return the expression
     */
    public String defaultValue() default "";

    /**
     * Whether the column is an auto-generated key (not written by INSERT).
     *
     * @return the flag
     */
    public boolean serial() default false;

    /**
     * ON DELETE action of the foreign key, for example {@code CASCADE}.
     *
     * @return the action
     */
    public String onDelete() default "";

    /**
     * Maximum length of a {@code String} column; {@code 0} or less (the default is {@code -1}) uses
     * {@link Model#DEFAULT_VARCHAR_SIZE}, both for the column type and for {@code cutOffStringLength}; the validation
     * only checks lengths set above {@code 0}.
     *
     * @return the length
     */
    public int varchar() default -1;

    /**
     * Whether a {@code String} column is unbounded text.
     *
     * @return the flag
     */
    public boolean text() default false;

    /**
     * Whether migrations create an index on the column.
     *
     * @return the flag
     */
    public boolean index() default false;

    /**
     * Index name; defaults to {@code index_<table>_<column>}.
     *
     * @return the index name
     */
    public String indexName() default "";

    /**
     * Element type of a {@code List} field.
     *
     * @return the element class
     */
    public Class listType() default Object.class;

    /**
     * Reserved for a custom getter name.
     *
     * @return the getter name
     */
    public String get() default "";

    /**
     * Reserved for a custom setter name.
     *
     * @return the setter name
     */
    public String set() default "";

    /**
     * Whether a nested model without id is inserted before its owner.
     *
     * @return the flag
     */
    public boolean foreignInsert() default false;

    /**
     * Whether a nested model with id is saved before its owner.
     *
     * @return the flag
     */
    public boolean foreignUpdate() default false;

    /**
     * Reserved: whether a nested model is deleted with its owner.
     *
     * @return the flag
     */
    public boolean foreignDelete() default false;

    /**
     * Reserved: whether a nested model is filled from JSON.
     *
     * @return the flag
     */
    public boolean foreignFill() default false;

    /**
     * Whether a reference read from JSON ({@code Model.set}) must be given as an object such as {@code {"id": 1}}.
     * With the default {@code true}, a plain id ({@code 1}) is ignored, in a single reference and in an array or list
     * of references; with {@code false}, a plain id loads that row.
     *
     * @return the flag
     */
    public boolean foreignOnlyObject() default true;

//    public boolean foreignUnique() default false;
    /**
     * Whether {@link Model#validate()} checks the column.
     *
     * @return the flag
     */
    public boolean validate() default true;

    /**
     * Total digits of a numeric column; {@code -1} for the default.
     *
     * @return the digits
     */
    public int numeric() default -1;

    /**
     * Digits after the decimal point of a numeric column; {@code -1} for the default.
     *
     * @return the digits
     */
    public int decimal() default -1;

    /**
     * Whether queries of the model add an INNER JOIN to the referenced table.
     *
     * @return the flag
     */
    public boolean join() default false;
}
