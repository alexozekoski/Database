package github.alexozk.database.migration;

import github.alexozk.database.dialect.Dialect;

import github.alexozk.database.Database;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.model.ModelUtil;
import github.alexozk.database.model.Serial;
import github.alexozk.database.model.cast.Cast;
import java.lang.reflect.Field;
import java.util.List;

/**
 * One column of a {@link Table} migration: name, SQL type and constraints.
 *
 * <p>Columns read from the database are created with {@code exists = true}; columns added from a model are new
 * until the migration runs. The fluent methods ({@link #notnull()}, {@link #unique()}, {@link #defaultValue(String)}...)
 * return the same instance.</p>
 *
 * <pre>{@code
 * table.string("email", 120).notnull().unique();
 * table.integer("qty").defaultValue("0");
 * }</pre>
 *
 * @author Usuario
 */
public class Column {

    /** Column name. */
    private String name = null;

    /** Previous name, when the model renames the column ({@code oldValue} on {@code @Column}). */
    private String oldValue = null;

    /** SQL type, in upper case. */
    private String type = null;

    /** Whether the column is {@code NOT NULL}. */
    private boolean notnull = false;

    /** Whether the column is {@code UNIQUE}. */
    private boolean unique = false;

    /** Whether the database numbers the column on insert. */
    private boolean autoincrement = false;

    /** Whether the column is (part of) the primary key. */
    private boolean primary = false;

    /** Foreign key action on delete ({@code CASCADE}, {@code SET NULL}...), or {@code null}. */
    private String ondelete = null;

    /** Foreign key action on update, or {@code null}. */
    private String onupdate = null;

    /** Table the foreign key references, or {@code null}. */
    private String foreignTable = null;

    /** Column the foreign key references, or {@code null}. */
    private String foreignColumn = null;

    /** Default value as SQL text ({@code DEFAULT}), or {@code null}. */
    private String value = null;

    /** Dialect that renders the column. */
    private Dialect types;

    /** Whether the definition changed since it was read. */
    private boolean modified = true;

    /** Whether the column has (or should have) an index. */
    private boolean index = false;

    /** Name of the index; empty for the default {@code index_<table>_<column>}. */
    private String indexName = "";

    /** Name of the single-column unique index or constraint that makes an existing column unique. */
    private String uniqueIndexName = null;

    /** Names of the indexes that include this column in the database. */
    private final java.util.Set<String> existingIndexes = new java.util.HashSet<>();

    /** Whether the column was read from the database. */
    private boolean exists;

    /** Whether the column holds an array or list of references (a JSON array of ids, without a foreign key). */
    private boolean referenceList;

    /** Whether the column exists in the database but no longer in the model, so a migration may drop it. */
    private boolean delete = false;

    /** Type exactly as declared in the database catalog (existing columns only). */
    private String nativeType = null;

    /** Definition the model expects for an existing column, used to detect and apply type changes. */
    private Column target = null;

    /**
     * Creates the column described by a model field annotated with {@link github.alexozk.database.model.Column} and
     * adds it to the table.
     *
     * @param table the table being migrated
     * @param database the database (its dialect decides the SQL type)
     * @param field the annotated model field
     * @return the new column, or {@code null} when no type could be determined
     */
    public static Column fieldToColumn(Table table, Database database, Field field) {
        github.alexozk.database.model.Column col = field.getAnnotation(github.alexozk.database.model.Column.class);

        github.alexozk.database.migration.Column colmig = null;
        if (col.serial()) {
            colmig = table.bigserial(col.value());
        } else if (!col.type().isEmpty()) {
            colmig = table.custom(col.value(), col.type());
        } else {
            String coluna = col.value();
            try {
                Class type = field.getType().isArray() ? field.getType().getComponentType() : (List.class.isAssignableFrom(field.getType()) ? col.listType() : field.getType());
                Cast cast = ModelUtil.getCast(type);
                if (cast != null) {
                    String t = cast.dataType(field, type, database);
                    colmig = table.custom(coluna, t);
                }
            } catch (IllegalArgumentException unsupported) {
                throw unsupported; // a field type the library refuses (java.sql.Blob) must stop the migration
            } catch (Exception ex) {
                LogDatabase.printError(ex);
            }
        }

        if (colmig == null) {
            return null;
        }
        colmig.setIndex(col.index());
        colmig.setIndexName(col.indexName().isEmpty()
                ? "index_" + table.getName() + "_" + col.value() : col.indexName());
        if (col.notnull()) {
            colmig = colmig.notnull();
        }
        if (col.unique()) {
            colmig = colmig.unique();
        }
        boolean many = field.getType().isArray() || List.class.isAssignableFrom(field.getType());
        if (many) {
            // an array or list of references is stored as a JSON array of ids: a FOREIGN KEY cannot check that
            colmig.setReferenceList(ModelUtil.isForeign(col));
        } else if (!col.foreignKey().equals(Serial.class)) {
            colmig = colmig.foreignKey(col.foreignKey());
        } else {
            if (!col.foreign().isEmpty() && !col.key().isEmpty()) {
                colmig.foreignKey(col.foreign(), col.key());
            }
        }
        if (!col.defaultValue().isEmpty()) {
            colmig = colmig.defaultValue(col.defaultValue());
        }
        if (!col.onDelete().isEmpty()) {
            colmig.onDelete(col.onDelete());
        }
        return colmig;
    }

    /**
     * Creates a column.
     *
     * @param name the column name
     * @param type the SQL type (upper-cased)
     * @param types the dialect used to render the column
     * @param exists whether the column already exists in the database
     */
    public Column(String name, String type, Dialect types, boolean exists) {
        this.name = name;
        this.type = type.toUpperCase(java.util.Locale.ROOT);
        this.types = types;
        this.exists = exists;
    }

    /**
     * Adds {@code NOT NULL}.
     *
     * @return this column
     */
    public Column notnull() {
        return notnull(true);
    }

    /**
     * Sets whether the column is {@code NOT NULL}.
     *
     * @param notnull {@code true} for NOT NULL
     * @return this column
     */
    public Column notnull(boolean notnull) {
        setNotnull(notnull);
        return this;
    }

    /**
     * Removes {@code NOT NULL}.
     *
     * @return this column
     */
    public Column nullable() {
        return nullable(true);
    }

    /**
     * Sets whether the column accepts {@code NULL}.
     *
     * @param nullable {@code true} to accept NULL
     * @return this column
     */
    public Column nullable(boolean nullable) {
        return notnull(!nullable);
    }

    /**
     * Returns whether the column is {@code NOT NULL}.
     *
     * @return the flag
     */
    public boolean isNotnull() {
        return notnull;
    }

    /**
     * Sets whether the column is {@code NOT NULL}.
     *
     * @param notnull the flag
     */
    public void setNotnull(boolean notnull) {
        this.notnull = notnull;
        checkModified();
    }

    /**
     * Adds {@code UNIQUE}.
     *
     * @return this column
     */
    public Column unique() {
        return unique(true);
    }

    /**
     * Sets whether the column is {@code UNIQUE}.
     *
     * @param unique the flag
     * @return this column
     */
    public Column unique(boolean unique) {
        setUnique(unique);
        return this;
    }

    /**
     * Returns whether the column is {@code UNIQUE}.
     *
     * @return the flag
     */
    public boolean isUnique() {
        return unique;
    }

    /**
     * Sets whether the column is {@code UNIQUE}.
     *
     * @param unique the flag
     */
    public void setUnique(boolean unique) {
        this.unique = unique;
        checkModified();
    }

    /**
     * Marks the column as auto-incremented (the dialect adds its keyword, if any).
     *
     * @return this column
     */
    public Column autoincrement() {
        return autoincrement(true);
    }

    /**
     * Sets whether the column is auto-incremented.
     *
     * @param autoincrement the flag
     * @return this column
     */
    public Column autoincrement(boolean autoincrement) {
        setAutoincrement(autoincrement);
        return this;
    }

    /**
     * Returns whether the column is auto-incremented.
     *
     * @return the flag
     */
    public boolean isAutoincrement() {
        return autoincrement;
    }

    /**
     * Sets whether the column is auto-incremented.
     *
     * @param autoincrement the flag
     */
    public void setAutoincrement(boolean autoincrement) {
        this.autoincrement = autoincrement;
        checkModified();
    }

    /**
     * Adds {@code PRIMARY KEY}.
     *
     * @return this column
     */
    public Column primaryKey() {
        return primaryKey(true);
    }

    /**
     * Sets whether the column is the primary key.
     *
     * @param primary the flag
     * @return this column
     */
    public Column primaryKey(boolean primary) {
        setPrimaryKey(primary);
        return this;
    }

    /**
     * Returns whether the column is the primary key.
     *
     * @return the flag
     */
    public boolean isPrimaryKey() {
        return primary;
    }

    /**
     * Sets whether the column is the primary key.
     *
     * @param primary the flag
     */
    public void setPrimaryKey(boolean primary) {
        this.primary = primary;
        checkModified();
    }

    /**
     * Sets the {@code ON DELETE} action of the foreign key.
     *
     * @param ondelete for example {@code CASCADE} or {@code SET NULL}
     * @return this column
     */
    public Column onDelete(String ondelete) {
        setOnDelete(ondelete);
        return this;
    }

    /**
     * Returns the {@code ON DELETE} action.
     *
     * @return the action, or {@code null}
     */
    public String getOnDelete() {
        return ondelete;
    }

    /**
     * Sets the {@code ON DELETE} action.
     *
     * @param ondelete the action
     */
    public void setOnDelete(String ondelete) {
        this.ondelete = ondelete;
        checkModified();
    }

    /**
     * Sets the {@code ON UPDATE} action of the foreign key.
     *
     * @param onupdate for example {@code CASCADE}
     * @return this column
     */
    public Column onUpdate(String onupdate) {
        setOnUpdate(onupdate);
        return this;
    }

    /**
     * Returns the {@code ON UPDATE} action.
     *
     * @return the action, or {@code null}
     */
    public String getOnUpdate() {
        return onupdate;
    }

    /**
     * Sets the {@code ON UPDATE} action.
     *
     * @param onupdate the action
     */
    public void setOnUpdate(String onupdate) {
        this.onupdate = onupdate;
        checkModified();
    }

    /**
     * Sets the {@code DEFAULT} expression (written as-is into the DDL).
     *
     * @param value for example {@code 0} or {@code CURRENT_TIMESTAMP}
     * @return this column
     */
    public Column defaultValue(String value) {
        setDefaultValue(value);
        return this;
    }

    /**
     * Returns the {@code DEFAULT} expression.
     *
     * @return the expression, or {@code null}
     */
    public String getDefaultValue() {
        return value;
    }

    /**
     * Sets the {@code DEFAULT} expression.
     *
     * @param value the expression
     */
    public void setDefaultValue(String value) {
        this.value = value;
        checkModified();
    }

    /**
     * References the {@code id} column of a model's table.
     *
     * @param model the referenced model
     * @return this column
     */
    public Column foreignKey(Class<? extends Serial> model) {
        return foreignKey(model, "id");
    }

    /**
     * References a column of a model's table.
     *
     * @param table the referenced model
     * @param column the referenced column
     * @return this column
     */
    public Column foreignKey(Class<? extends Serial> table, String column) {
        return foreignKey(ModelUtil.getTable(table), column);
    }

    /**
     * References a column of another table.
     *
     * @param table the referenced table
     * @param column the referenced column
     * @return this column
     */
    public Column foreignKey(String table, String column) {
        setForeignTable(table);
        setForeignColumn(column);
        return this;
    }

    /**
     * Returns the referenced table.
     *
     * @return the table, or {@code null}
     */
    public String getForeignTable() {
        return foreignTable;
    }

    /**
     * Sets the referenced table.
     *
     * @param foreignTable the table
     */
    public void setForeignTable(String foreignTable) {
        this.foreignTable = foreignTable;
        checkModified();
    }

    /**
     * Returns the referenced column.
     *
     * @return the column, or {@code null}
     */
    public String getForeignColumn() {
        return foreignColumn;
    }

    /**
     * Sets the referenced column.
     *
     * @param foreignColumn the column
     */
    public void setForeignColumn(String foreignColumn) {
        this.foreignColumn = foreignColumn;
        checkModified();
    }

    @Override
    public String toString() {
        return createRow();
    }

    /** Called after each change of the definition; nothing to do for now. */
    private void checkModified() {

    }

    /**
     * Renders the column definition used inside CREATE TABLE and ADD COLUMN, for example
     * {@code "email" VARCHAR(120) NOT NULL UNIQUE}.
     *
     * @return the definition
     */
    public String createRow() {
        String row = github.alexozk.database.dialect.Dialect.quoteName(types, name) + " " + type;
        if (notnull) {
            row += " NOT NULL";
        }
        if (unique) {
            row += " UNIQUE";
        }
        if (primary) {
            row += " PRIMARY KEY";
        }

        if (autoincrement) {
            String incre = types.increment();
            if (incre != null) {
                row += " " + incre;
            }
        }
        if (foreignTable != null && foreignColumn != null) {
            row += " REFERENCES " + github.alexozk.database.dialect.Dialect.quoteName(types, foreignTable) + "(" + github.alexozk.database.dialect.Dialect.quoteName(types, foreignColumn) + ")";
        }
        if (ondelete != null) {
            row += " ON DELETE " + ondelete;
        }
        if (onupdate != null) {
            row += " ON UPDATE " + onupdate;
        }
        if (value != null) {
            row += " DEFAULT " + value;
        }
        return row;
    }

    /**
     * Returns the column name.
     *
     * @return the name
     */
    public String getName() {
        return name;
    }

    /**
     * Returns the previous name when the column is being renamed.
     *
     * @return the old name, or {@code null}
     */
    public String getOldValue() {
        return oldValue;
    }

    /**
     * Sets the previous name of a renamed column.
     *
     * @param oldValue the old name, or {@code null}
     */
    public void setOldValue(String oldValue) {
        this.oldValue = oldValue == null || oldValue.isEmpty() ? null : oldValue;
        checkModified();
    }

    /**
     * Sets the column name.
     *
     * @param name the name
     */
    public void setName(String name) {
        this.name = name;
        checkModified();
    }

    /**
     * Returns the SQL type.
     *
     * @return the type
     */
    public String getType() {
        return type;
    }

    /**
     * Sets the SQL type.
     *
     * @param type the type
     */
    public void setType(String type) {
        this.type = type.toUpperCase(java.util.Locale.ROOT);
        checkModified();
    }

    /**
     * Returns the type exactly as declared in the database, for example {@code character varying(80)} on
     * PostgreSQL or {@code VARCHAR(80)} on SQLite.
     *
     * @return the declared type, or {@code null} for columns that do not exist yet
     */
    public String getNativeType() {
        return nativeType;
    }

    /**
     * Sets the type as declared in the database.
     *
     * @param nativeType the declared type
     */
    public void setNativeType(String nativeType) {
        this.nativeType = nativeType;
    }

    /**
     * Returns the definition the model expects for this existing column.
     *
     * @return the model definition, or {@code null} when the column is not mapped by the model
     */
    public Column getTarget() {
        return target;
    }

    /**
     * Whether the model definition asks for another {@code NOT NULL} than the existing column has. Primary keys are
     * never reported.
     *
     * @return {@code true} when {@code NOT NULL} has to be added or removed
     */
    public boolean isNotnullChanged() {
        return comparable() && notnull != target.isNotnull();
    }

    /**
     * Whether the model definition asks for another {@code UNIQUE} than the existing column has (a unique index or
     * constraint over this column alone). Primary keys are never reported.
     *
     * @return {@code true} when {@code UNIQUE} has to be added or removed
     */
    public boolean isUniqueChanged() {
        return comparable() && unique != target.isUnique();
    }

    /**
     * Whether the model definition asks for another {@code DEFAULT} than the existing column has, compared with
     * {@link #sameDefault(String, String)}. Primary keys are never reported.
     *
     * @return {@code true} when the default has to be set or dropped
     */
    public boolean isDefaultChanged() {
        return comparable() && !sameDefault(value, target.getDefaultValue());
    }

    /**
     * Whether {@code NOT NULL}, {@code UNIQUE} or {@code DEFAULT} differ from the model definition.
     *
     * @return {@code true} when one of them has to change
     */
    public boolean isFlagsChanged() {
        return isNotnullChanged() || isUniqueChanged() || isDefaultChanged() || isListForeignKeyStale();
    }

    /**
     * Whether the column holds an array or list of references (a JSON array of ids) but still has the
     * {@code FOREIGN KEY} that older versions declared on it, which makes every insert of a non-empty array fail. Only
     * SQLite could create such a column; the migration rebuilds the table without that key.
     *
     * @return {@code true} when the foreign key has to be removed
     */
    public boolean isListForeignKeyStale() {
        return comparable() && target.isReferenceList() && foreignTable != null;
    }

    /**
     * Whether the column holds an array or list of references, stored as a JSON array of ids.
     *
     * @return the flag
     */
    public boolean isReferenceList() {
        return referenceList;
    }

    /**
     * Marks the column as an array or list of references, stored as a JSON array of ids.
     *
     * @param referenceList the flag
     */
    public void setReferenceList(boolean referenceList) {
        this.referenceList = referenceList;
    }

    /**
     * Whether the flags of this column can be compared with the model: an existing, kept column that is not a key or auto-incremented.
     *
     * @return {@code true} when NOT NULL, UNIQUE and DEFAULT may be compared
     */
    private boolean comparable() {
        return exists && !delete && target != null && !primary && !target.isPrimaryKey() && !target.isAutoincrement();
    }

    /**
     * Compares two column defaults as SQL text, ignoring how each database writes them back: PostgreSQL casts
     * ({@code 'a'::character varying}), surrounding parentheses, the quotes of string literals (MySQL returns them
     * without quotes), the case of keywords, {@code now()} versus {@code CURRENT_TIMESTAMP}, {@code true} and
     * {@code false} versus {@code 1} and {@code 0}, and {@code NULL} versus no default.
     *
     * @param first a default, or {@code null}
     * @param second another default, or {@code null}
     * @return {@code true} when both describe the same default
     */
    public static boolean sameDefault(String first, String second) {
        return normalizeDefault(first).equals(normalizeDefault(second));
    }

    /**
     * Rewrites a default in one canonical form for {@link #sameDefault(String, String)}.
     *
     * @param value the default as a database or a model writes it, or {@code null}
     * @return the canonical text; an empty string for no default
     */
    private static String normalizeDefault(String value) {
        if (value == null) {
            return "";
        }
        String text = value.trim();
        boolean changed = true;
        while (changed) {
            changed = false;
            String uncast = text.replaceFirst("::[A-Za-z_][A-Za-z0-9_ ]*(\\([0-9, ]*\\))?(\\[\\])?$", "").trim();
            if (!uncast.equals(text)) {
                text = uncast;
                changed = true;
            }
            if (text.startsWith("(") && text.endsWith(")") && closesAtEnd(text)) {
                text = text.substring(1, text.length() - 1).trim();
                changed = true;
            }
        }
        if (text.equalsIgnoreCase("NULL")) {
            return "";
        }
        if (text.length() >= 2 && text.startsWith("'") && text.endsWith("'")) {
            return "'" + text.substring(1, text.length() - 1).replace("''", "'");
        }
        if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false")) {
            return text.equalsIgnoreCase("true") ? "'1" : "'0"; // MySQL keeps booleans as TINYINT and returns 1 or 0
        }
        if (text.matches("(?i)current_timestamp|current_date|current_time|now\\(\\)")) {
            return text.equalsIgnoreCase("now()") ? "current_timestamp" : text.toLowerCase(java.util.Locale.ROOT);
        }
        // anything else without parentheses is a literal: 18 and '18' are the same default, and MySQL returns
        // string defaults unquoted ("a b" for 'a b'); expressions keep their text
        return text.contains("(") ? text : "'" + text;
    }

    /**
     * Whether the parenthesis opening the text is the one closing it.
     *
     * @param text text that starts with {@code (}
     * @return whether that parenthesis closes at the last character
     */
    private static boolean closesAtEnd(String text) {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0 && i < text.length() - 1) {
                    return false;
                }
            }
        }
        return depth == 0;
    }

    /**
     * Sets the definition the model expects for this existing column.
     *
     * @param target the model definition
     */
    public void setTarget(Column target) {
        this.target = target;
    }

    /**
     * Returns whether the definition changed since it was loaded.
     *
     * @return the flag
     */
    public boolean isModified() {
        return modified;
    }

    /**
     * Returns whether an index is requested for the column.
     *
     * @return the flag
     */
    public boolean isIndex() {
        return index;
    }

    /**
     * Returns the unique index or constraint of an existing column, as read from the database.
     *
     * @return the name, or {@code null} when the column is not unique (or not read from the database)
     */
    public String getUniqueIndexName() {
        return uniqueIndexName;
    }

    /**
     * Records the unique index or constraint of an existing column (read from the database).
     *
     * @param uniqueIndexName the index name, or {@code null}
     */
    public void setUniqueIndexName(String uniqueIndexName) {
        this.uniqueIndexName = uniqueIndexName;
    }

    /**
     * Returns the requested index name.
     *
     * @return the name, or an empty string for the default {@code index_<table>_<column>}
     */
    public String getIndexName() {
        return indexName;
    }

    /**
     * Sets the requested index name.
     *
     * @param indexName the name
     */
    public void setIndexName(String indexName) {
        this.indexName = indexName == null ? "" : indexName;
    }

    /**
     * Records an index that already exists in the database for this column.
     *
     * @param indexName the index name
     */
    public void addExistingIndex(String indexName) {
        existingIndexes.add(indexName);
    }

    /**
     * Returns whether an index already exists in the database for this column.
     *
     * @param indexName the index name
     * @return {@code true} if it exists
     */
    public boolean indexExists(String indexName) {
        return existingIndexes.contains(indexName);
    }

    /**
     * Returns the indexes that exist in the database for this column (as read by {@code getColumns}, which includes
     * unique indexes, the primary key index and indexes over several columns).
     *
     * @return the names, read-only
     */
    public java.util.Set<String> getExistingIndexes() {
        return java.util.Collections.unmodifiableSet(existingIndexes);
    }

    /** Name of the column before a rename by the migration (kept after the rename runs). */
    private String previousName;

    /** Gives the type in each dialect, for columns added with the type methods of {@link Table}. */
    private java.util.function.Function<Dialect, String> typeFactory;

    /**
     * Sets how to compute the type in each dialect, for {@link #setDialect(Dialect)}.
     *
     * @param typeFactory the type in each dialect
     */
    void setTypeFactory(java.util.function.Function<Dialect, String> typeFactory) {
        this.typeFactory = typeFactory;
    }

    /**
     * Renders the column with another dialect, taking the type of that dialect when the column knows it.
     *
     * @param dialect the new dialect
     */
    void setDialect(Dialect dialect) {
        this.types = dialect;
        if (typeFactory != null) {
            this.type = typeFactory.apply(dialect);
        }
    }

    /**
     * Name of the column before the migration renamed it.
     *
     * @return the old name, or {@code null}
     */
    String getPreviousName() {
        return previousName;
    }

    /**
     * Remembers the name of the column before a rename.
     *
     * @param previousName the old name
     */
    void setPreviousName(String previousName) {
        this.previousName = previousName;
    }

    /**
     * Forgets an index that was dropped from the database.
     *
     * @param indexName the index name
     */
    public void removeExistingIndex(String indexName) {
        existingIndexes.remove(indexName);
    }

    /**
     * Sets whether an index is requested for the column.
     *
     * @param index the flag
     */
    public void setIndex(boolean index) {
        this.index = index;
        checkModified();
    }

    /**
     * Requests an index on the column.
     *
     * @return this column
     */
    public Column index() {
        return index(true);
    }

    /**
     * Sets whether an index is requested on the column.
     *
     * @param index the flag
     * @return this column
     */
    public Column index(boolean index) {
        setIndex(index);
        return this;
    }

    /**
     * Returns whether the column exists in the database.
     *
     * @return the flag
     */
    public boolean exists() {
        return exists;
    }

    /**
     * Sets whether the column exists in the database.
     *
     * @param exists the flag
     */
    public void setExists(boolean exists) {
        this.exists = exists;
    }

    /**
     * Returns whether the column exists in the database but is no longer declared by the model.
     *
     * @return the flag
     */
    public boolean isDeleted() {
        return delete;
    }

    /**
     * Marks the column as removed from the model.
     *
     * @param delete the flag
     */
    public void setDeleted(boolean delete) {
        this.delete = delete;
    }

}
