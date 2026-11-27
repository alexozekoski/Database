package github.alexozk.database.migration;

import github.alexozk.database.dialect.Dialect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import github.alexozk.database.Database;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelUtil;
import java.lang.reflect.Field;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Migration of one table: the columns that exist in the database plus the columns declared by a model or added
 * by hand.
 *
 * <p>Get one with {@link Database#table(String)} or {@link Database#migrate(Class)}, inspect the pending SQL
 * ({@link #getAlterColumnsQuery()}, {@link #getDropColumnsQuery()}, {@link #getRenameColumnsQuery()},
 * {@link #getIndexColumnsQuery()}) and apply it with {@link #update(boolean, boolean, boolean)}.</p>
 *
 * <pre>{@code
 * Table table = db.table("products");
 * table.serialID();
 * table.string("name", 80).notnull();
 * table.decimal("price", 10, 2);
 * table.create();
 * }</pre>
 *
 * @author Usuario
 */
public class Table {

    /** Table name. */
    private final String name;

    /** Existing columns and columns added to the definition. */
    private final List<Column> columns = new ArrayList();

    /** Dialect that renders the DDL. */
    private Dialect migration;

    /** Database the statements run on. */
    private Database database;

    /** Whether the table exists in the database. */
    private boolean exists = false;

    /**
     * Creates the migration of a table, loading its current columns when it exists.
     *
     * @param name the table name
     * @param database the database
     * @throws SQLException if the metadata cannot be read
     */
    public Table(String name, Database database) throws SQLException {
        this.name = name;
        this.migration = database.getDialect();
        this.database = database;
        if (database.hasTable(name)) {
            exists = true;
            Column[] cols = database.getColumns(name);
            for (Column col : cols) {
                columns.add(col);
            }
        }
    }

    /**
     * Adds the columns of {@link github.alexozk.database.model.ModelSerial}: {@code id}, {@code created} and {@code updated}.
     */
    public void serialModel() {
        serialID();
        datetime("created").notnull();
        datetime("updated").notnull();
    }

    /**
     * Adds a {@code VARCHAR(size)} column.
     *
     * @param column the column name
     * @param size the maximum length
     * @return the new column
     */
    public Column string(String column, int size) {
        return add(column, d -> d.varchar(size));
    }

    /**
     * Adds a {@code VARCHAR(255)} column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column string(String column) {
        return string(column, 255);
    }

    /**
     * Adds a text column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column text(String column) {
        return add(column, d -> d.text());
    }

    /**
     * Adds a boolean column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column booleano(String column) {
        return add(column, d -> d.booleano());
    }

    /**
     * Adds a 32-bit integer column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column integer(String column) {
        return add(column, d -> d.integer());
    }

    /**
     * Adds a 64-bit integer column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column bigint(String column) {
        return add(column, d -> d.bigint());
    }

    /**
     * Adds an auto-incremented 32-bit primary key column, numbered by the database on every engine (like
     * {@link #bigserial(String)}).
     *
     * @param column the column name
     * @return the new column
     */
    public Column serial(String column) {
        return add(column, d -> d.serial()).autoincrement().primaryKey();
    }

    /**
     * Adds a column with an explicit SQL type.
     *
     * @param column the column name
     * @param type the SQL type
     * @return the new column
     */
    public Column custom(String column, String type) {
        return add(column, type);
    }

    /**
     * Adds a column whose type is the name of a {@link java.sql.Types} code.
     *
     * @param column the column name
     * @param JDBCtype the JDBC type code
     * @return the new column
     */
    public Column custom(String column, int JDBCtype) {
        return add(column, java.sql.JDBCType.valueOf(JDBCtype).getName());
    }

    /**
     * Adds an auto-incremented 64-bit primary key column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column bigserial(String column) {
        return add(column, d -> d.bigserial()).autoincrement().primaryKey();
    }

    /**
     * Adds a numeric column with the default precision.
     *
     * @param column the column name
     * @return the new column
     */
    public Column numeric(String column) {
        return add(column, d -> d.numeric());
    }

    /**
     * Adds a {@code NUMERIC(inteiro,decimal)} column.
     *
     * @param column the column name
     * @param inteiro the total number of digits
     * @param decimal the digits after the decimal point
     * @return the new column
     */
    public Column numeric(String column, int inteiro, int decimal) {
        return add(column, d -> d.numeric(inteiro, decimal));
    }

    /**
     * Adds a decimal column with the default precision.
     *
     * @param column the column name
     * @return the new column
     */
    public Column decimal(String column) {
        return add(column, d -> d.decimal());
    }

    /**
     * Adds a {@code DECIMAL(inteiro,decimal)} column.
     *
     * @param column the column name
     * @param inteiro the total number of digits
     * @param decimal the digits after the decimal point
     * @return the new column
     */
    public Column decimal(String column, int inteiro, int decimal) {
        return add(column, d -> d.decimal(inteiro, decimal));
    }

    /**
     * Adds a date column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column date(String column) {
        return add(column, d -> d.date());
    }

    /**
     * Adds a date-time column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column datetime(String column) {
        return add(column, d -> d.datetime());
    }

    /**
     * Adds a time column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column time(String column) {
        return add(column, d -> d.time());
    }

    /**
     * Adds a {@code CHAR(size)} column.
     *
     * @param column the column name
     * @param size the length
     * @return the new column
     */
    public Column character(String column, int size) {
        return add(column, d -> d.character(size));
    }

    /**
     * Adds a {@code CHAR(1)} column.
     *
     * @param column the column name
     * @return the new column
     */
    public Column character(String column) {
        return character(column, 1);
    }

    /**
     * Adds a column with a type given as text.
     *
     * @param col the column name
     * @param type the SQL type
     * @return the new column
     */
    private Column add(String col, String type) {
        Column column = new Column(col, type, database.getDialect(), false);
        columns.add(column);
        return column;
    }

    /**
     * Adds a column whose type depends on the dialect, so that {@link #setDatabase(Database)} can render it again.
     *
     * @param col the column name
     * @param type the type in each dialect
     * @return the new column
     */
    private Column add(String col, java.util.function.Function<Dialect, String> type) {
        Column column = add(col, type.apply(database.getDialect()));
        column.setTypeFactory(type);
        return column;
    }

    /**
     * Returns the table name.
     *
     * @return the name
     */
    public String getName() {
        return name;
    }

    /**
     * Returns every known column (existing and new).
     *
     * @return a copy of the column list
     */
    public Column[] getColumns() {
        return columns.toArray(new Column[columns.size()]);
    }

    /**
     * Adds the auto-incremented {@code id} primary key.
     *
     * @return the new column
     */
    public Column serialID() {
        return bigserial("id");
    }

    /**
     * Renders the column list of CREATE TABLE, between parentheses.
     *
     * @return the column definitions
     */
    @Override
    public String toString() {
        return build().toString();
    }

    /**
     * Renders the column definitions and constraints of {@code CREATE TABLE}.
     *
     * @return the text between and including the parentheses
     */
    private StringBuilder build() {
        StringBuilder sb = new StringBuilder();
        sb.append("(\n");
        int p = 1;
        for (Column c : columns) {
            sb.append(c.toString());
            if (p++ != columns.size()) {
                sb.append(",\n");
            }
        }
        sb.append("\n);");
        return sb;
    }

    /**
     * Returns the full CREATE TABLE statement.
     *
     * @return the statement
     */
    public String getCreateQuery() {
        return migration.createTable(name) + " " + toString();
    }

    /**
     * Returns the DROP TABLE statement.
     *
     * @return the statement
     */
    public String getDropTableQuery() {
        return migration.dropTable(name);
    }

    /**
     * Returns a statement creating one index over every indexed column.
     *
     * @param indexName the index name
     * @return the statement, or {@code null} when no column is indexed
     */
    public String getIndexQuery(String indexName) {
        List<String> cols = new ArrayList();
        for (Column col : columns) {
            if (col.isIndex()) {
                cols.add(col.getName());
            }
        }
        if (cols.isEmpty()) {
            return null;
        }
        return migration.createIndex(indexName, name, cols.toArray(new String[cols.size()]));
    }

    /**
     * Returns the columns that exist in the database but are no longer declared by the model.
     *
     * @return the removed columns
     */
    public Column[] getDeletedColumns() {
        List<Column> cols = new ArrayList();
        for (Column col : columns) {
            if (col.isDeleted()) {
                cols.add(col);
            }
        }
        return cols.toArray(new Column[cols.size()]);
    }

    /**
     * Returns the columns with an index requested by the model or present in the database.
     *
     * @return the indexed columns
     */
    public Column[] getIndexColumns() {
        List<Column> cols = new ArrayList<>();
        for (Column column : columns) {
            if (column.isIndex() && !column.isDeleted()) {
                cols.add(column);
            }
        }
        return cols.toArray(new Column[cols.size()]);
    }

    /**
     * The index name of a column: its {@code indexName}, or {@code index_<table>_<column>}.
     *
     * @param column the column
     * @return the name
     */
    private String indexName(Column column) {
        return column.getIndexName().isEmpty()
                ? "index_" + name + "_" + column.getName() : column.getIndexName();
    }

    /**
     * Returns the SQL of the requested indexes that do not exist yet.
     *
     * @return one CREATE INDEX per line, or {@code null} when none is pending
     */
    public String getIndexColumnsQuery() {
        List<String> queries = new ArrayList<>();
        for (Column column : getIndexColumns()) {
            String index = indexName(column);
            if (!column.indexExists(index)) {
                queries.add(migration.createIndex(index, name, column.getName()) + ";");
            }
        }
        return queries.isEmpty() ? null : String.join("\n", queries);
    }

    /**
     * Creates the requested indexes that do not exist yet.
     *
     * @return {@code true} if at least one index was created
     * @throws Exception if an index cannot be created
     */
    public boolean createIndexes() throws Exception {
        boolean created = false;
        for (Column column : getIndexColumns()) {
            String index = indexName(column);
            if (!column.indexExists(index)) {
                database.tryExecuteUpdate(migration.createIndex(index, name, column.getName()));
                column.addExistingIndex(index);
                created = true;
            }
        }
        return created;
    }

    /**
     * Returns the indexes created by the migration (named {@code index_<table>_<column>}, also under the column's
     * old name after a rename) on columns whose field lost {@code index = true}. Indexes created by hand or with a
     * custom name, unique indexes and the primary key are never listed, and nothing is listed for a column the model
     * still indexes (after a rename or a new {@code indexName} the old index is kept next to the new one).
     *
     * @return the index name of each removed index, mapped to its column
     */
    public java.util.Map<String, Column> getRemovedIndexes() {
        java.util.Map<String, Column> removed = new java.util.LinkedHashMap<>();
        for (Column column : columns) {
            Column target = column.getTarget();
            if (!column.exists() || column.isDeleted() || target == null || target.isIndex()) {
                continue;
            }
            List<String> generated = new ArrayList<>();
            generated.add("index_" + name + "_" + column.getName());
            if (column.getPreviousName() != null && !column.getPreviousName().isEmpty()) {
                generated.add("index_" + name + "_" + column.getPreviousName());
            }
            for (String existing : column.getExistingIndexes()) {
                boolean ours = generated.stream().anyMatch(existing::equalsIgnoreCase);
                if (ours && !existing.equalsIgnoreCase(column.getUniqueIndexName())) {
                    removed.put(existing, column);
                }
            }
        }
        return removed;
    }

    /**
     * Returns the statements that drop the indexes of {@link #getRemovedIndexes()}, for inspection before
     * {@link #dropRemovedIndexes()}.
     *
     * @return the statements, empty when no index was removed from the model
     */
    public List<String> getDropRemovedIndexesQueries() {
        List<String> statements = new ArrayList<>();
        for (java.util.Map.Entry<String, Column> index : getRemovedIndexes().entrySet()) {
            statements.add(migration.dropIndex(index.getKey(), name, index.getValue().getName()));
        }
        return statements;
    }

    /**
     * Drops the indexes of {@link #getRemovedIndexes()} in one transaction (dropping an index loses no data).
     *
     * @return {@code true} when an index was dropped
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public boolean dropRemovedIndexes() throws SQLException, Exception {
        java.util.Map<String, Column> removed = getRemovedIndexes();
        if (removed.isEmpty()) {
            return false;
        }
        database.tryExecuteSchemaChange(getDropRemovedIndexesQueries());
        for (java.util.Map.Entry<String, Column> index : removed.entrySet()) {
            index.getValue().removeExistingIndex(index.getKey());
        }
        return true;
    }

    /**
     * Returns the columns that do not exist in the database yet.
     *
     * @return the new columns
     */
    public Column[] getNonExistentColumns() {
        List<Column> cols = new ArrayList();
        for (Column col : columns) {
            if (!col.exists()) {
                cols.add(col);
            }
        }
        return cols.toArray(new Column[cols.size()]);
    }

    /**
     * Returns the SQL that adds the new columns.
     *
     * @return the ALTER TABLE statements, or {@code null} when none is pending
     */
    public String getAlterColumnsQuery() {
        Column[] cols = getNonExistentColumns();
        if (cols.length == 0) {
            return null;
        }
        return migration.addColumn(this, cols);
    }

    /**
     * Returns the existing columns whose declared type differs from the type generated by the model. Primary keys,
     * auto-generated columns and types the dialect does not know are never reported (see {@link Dialect#sameType}).
     *
     * @return the columns to change; each one carries its model definition in {@link Column#getTarget()}
     */
    public Column[] getChangedColumns() {
        List<Column> cols = new ArrayList();
        for (Column col : columns) {
            Column target = col.getTarget();
            if (!col.exists() || col.isDeleted() || target == null || col.getNativeType() == null
                    || col.isPrimaryKey() || target.isPrimaryKey() || target.isAutoincrement()) {
                continue;
            }
            if (!migration.sameType(col.getNativeType(), target.getType())) {
                cols.add(col);
            }
        }
        return cols.toArray(new Column[cols.size()]);
    }

    /**
     * Returns the existing columns whose foreign key in the database differs from the model: a different referenced
     * table or column, a different {@code ON DELETE}/{@code ON UPDATE} action, or a key the model declares and the
     * table does not have (or the reverse). {@code NO ACTION}, {@code RESTRICT} and no action are treated as the same.
     *
     * <p>The migration only reports these columns; changing a foreign key of a table with data is left to the
     * developer.</p>
     *
     * @return the columns; each one carries its model definition in {@link Column#getTarget()}
     */
    public Column[] getChangedForeignKeys() {
        List<Column> cols = new ArrayList<>();
        for (Column col : columns) {
            Column target = col.getTarget();
            if (col.exists() && !col.isDeleted() && target != null && !sameForeignKey(col, target)) {
                cols.add(col);
            }
        }
        return cols.toArray(new Column[cols.size()]);
    }

    /**
     * Whether the foreign key of an existing column matches the model (same table, column and actions).
     *
     * @param existing the column read from the database
     * @param target the column built from the model
     * @return whether nothing changes
     */
    private static boolean sameForeignKey(Column existing, Column target) {
        String table = existing.getForeignTable();
        if (table == null || target.getForeignTable() == null) {
            return table == null && target.getForeignTable() == null;
        }
        return table.equalsIgnoreCase(target.getForeignTable())
                && String.valueOf(existing.getForeignColumn()).equalsIgnoreCase(String.valueOf(target.getForeignColumn()))
                && foreignKeyAction(existing.getOnDelete()).equals(foreignKeyAction(target.getOnDelete()))
                && foreignKeyAction(existing.getOnUpdate()).equals(foreignKeyAction(target.getOnUpdate()));
    }

    /**
     * Normalizes an {@code ON DELETE}/{@code ON UPDATE} action; {@code NO ACTION} and {@code RESTRICT} count as none.
     *
     * @param action the action, or {@code null}
     * @return the action in upper case, or an empty string
     */
    private static String foreignKeyAction(String action) {
        String value = action == null ? "" : action.trim().replaceAll("\\s+", " ").toUpperCase(java.util.Locale.ROOT);
        return value.equals("NO ACTION") || value.equals("RESTRICT") ? "" : value;
    }

    /**
     * Returns the statements that give the changed columns their model types: {@code ALTER COLUMN} where the
     * engine supports it, a table rebuild otherwise (SQLite).
     *
     * @return the statements, empty when no type changes
     * @throws SQLException if the table structure cannot be read
     */
    public List<String> getChangeTypeQueries() throws SQLException {
        Column[] changed = getChangedColumns();
        List<String> statements = new ArrayList<>();
        for (Column column : changed) {
            String[] sql = migration.changeColumnType(this, column);
            if (sql == null) {
                return database.getRebuildTableQueries(this, changed);
            }
            java.util.Collections.addAll(statements, sql);
        }
        return statements;
    }

    /**
     * Returns the SQL that changes column types, for inspection before {@link #changeTypes()}.
     *
     * @return the statements separated by {@code ";\n"}, or {@code null} when no type changes
     * @throws SQLException if the table structure cannot be read
     */
    public String getChangeTypeQuery() throws SQLException {
        List<String> statements = getChangeTypeQueries();
        return statements.isEmpty() ? null : String.join(";\n", statements) + ";";
    }

    /**
     * Changes the type of the columns reported by {@link #getChangedColumns()}, all in one transaction: on
     * PostgreSQL and SQLite a failure (for example a value that does not fit the new type) leaves the table as it was.
     *
     * @return {@code true} when a type was changed
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public boolean changeTypes() throws SQLException, Exception {
        Column[] changed = getChangedColumns();
        if (changed.length == 0) {
            return false;
        }
        database.tryExecuteSchemaChange(getChangeTypeQueries());
        for (Column column : changed) {
            column.setNativeType(column.getTarget().getType());
        }
        return true;
    }

    /**
     * Returns the existing columns whose {@code NOT NULL}, {@code UNIQUE} or {@code DEFAULT} differ from the model
     * (see {@link Column#isFlagsChanged()}).
     *
     * @return the columns, empty when none differs
     */
    public Column[] getChangedFlagColumns() {
        List<Column> cols = new ArrayList<>();
        for (Column col : columns) {
            if (col.isFlagsChanged()) {
                cols.add(col);
            }
        }
        return cols.toArray(new Column[cols.size()]);
    }

    /**
     * Returns the statements that give the changed columns the {@code NOT NULL}, {@code UNIQUE} and {@code DEFAULT}
     * of the model: {@code ALTER TABLE} where the engine supports it, a table rebuild otherwise (SQLite, for
     * {@code NOT NULL}, {@code DEFAULT} and the removal of a {@code UNIQUE} declared with the table).
     *
     * @return the statements, empty when nothing changes
     * @throws SQLException if the table structure cannot be read
     */
    public List<String> getChangeFlagsQueries() throws SQLException {
        Column[] changed = getChangedFlagColumns();
        List<String> statements = new ArrayList<>();
        for (Column column : changed) {
            String[] sql = migration.changeColumnFlags(this, column);
            if (sql == null) {
                return database.getRebuildFlagsQueries(this, changed);
            }
            java.util.Collections.addAll(statements, sql);
        }
        return statements;
    }

    /**
     * Applies the {@code NOT NULL}, {@code UNIQUE} and {@code DEFAULT} of the model to the columns reported by
     * {@link #getChangedFlagColumns()}, all in one transaction: when existing rows break the new rule (a
     * {@code NULL} in a column that becomes {@code NOT NULL}, repeated values in one that becomes {@code UNIQUE})
     * the statement fails and, on PostgreSQL and SQLite, the table is left as it was.
     *
     * @return {@code true} when something was changed
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public boolean changeFlags() throws SQLException, Exception {
        Column[] changed = getChangedFlagColumns();
        if (changed.length == 0) {
            return false;
        }
        database.tryExecuteSchemaChange(getChangeFlagsQueries());
        for (Column column : changed) {
            Column target = column.getTarget();
            column.setNotnull(target.isNotnull());
            column.setDefaultValue(target.getDefaultValue());
            if (column.isUnique() != target.isUnique()) {
                column.setUnique(target.isUnique());
                column.setUniqueIndexName(target.isUnique() ? getName() + "_" + column.getName() + "_key" : null);
            }
        }
        return true;
    }

    /**
     * Returns the SQL that drops the removed columns, as {@link #dropColumns()} will run it (on SQLite a table
     * rebuild when a dropped column is indexed, unique, part of a foreign key or of the primary key).
     *
     * @return the statements, or {@code null} when none is pending
     */
    public String getDropColumnsQuery() {
        Column[] cols = getDeletedColumns();
        if (cols.length == 0) {
            return null;
        }
        try {
            List<String> statements = getDropColumnsQueries();
            return String.join(";\n", statements) + (statements.get(statements.size() - 1).endsWith(";") ? "" : ";");
        } catch (SQLException ex) {
            return migration.dropColumn(this, cols);
        }
    }

    /**
     * Returns the statements that drop the removed columns.
     *
     * @return the statements, empty when none is pending
     * @throws SQLException if the table structure cannot be read
     */
    public List<String> getDropColumnsQueries() throws SQLException {
        return database.getDropColumnsQueries(this, getDeletedColumns());
    }

    /**
     * Returns the existing columns that will be renamed ({@link Column#getOldValue()} is set).
     *
     * @return the renamed columns
     */
    public Column[] getRenamedColumns() {
        List<Column> cols = new ArrayList();
        for (Column col : columns) {
            if (col.exists() && col.getOldValue() != null) {
                cols.add(col);
            }
        }
        return cols.toArray(new Column[cols.size()]);
    }

    /**
     * Returns one RENAME COLUMN statement per renamed column.
     *
     * @return the statements
     */
    public String[] getRenameColumnsQueries() {
        Column[] cols = getRenamedColumns();
        String[] queries = new String[cols.length];
        for (int i = 0; i < cols.length; i++) {
            queries[i] = migration.renameColumn(this, cols[i]);
        }
        return queries;
    }

    /**
     * Returns the RENAME COLUMN statements joined by new lines.
     *
     * @return the statements, or {@code null} when none is pending
     */
    public String getRenameColumnsQuery() {
        String[] queries = getRenameColumnsQueries();
        return queries.length == 0 ? null : String.join("\n", queries);
    }

    /**
     * Renames the columns declared with {@code oldValue}; data is preserved.
     *
     * @return {@code true} if at least one column was renamed
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public boolean renameColumns() throws SQLException, Exception {
        Column[] cols = getRenamedColumns();
        if (cols.length == 0) {
            return false;
        }
        for (Column column : cols) {
            database.tryExecuteUpdate(migration.renameColumn(this, column));
            column.setOldValue(null);
        }
        return true;
    }

    /**
     * Adds the new columns to the table.
     *
     * @return {@code true} if columns were added
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public boolean alterColumns() throws SQLException, Exception {
        Column[] addedColumns = getNonExistentColumns();
        String query = getAlterColumnsQuery();
        if (query == null) {
            return false;
        }
        database.tryExecuteUpdate(query);
        for (Column column : addedColumns) {
            column.setExists(true);
        }
        return true;
    }

    /**
     * Drops the columns removed from the model.
     *
     * @return {@code true} if columns were dropped
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public boolean dropColumns() throws SQLException, Exception {
        Column[] dropped = getDeletedColumns();
        List<String> statements = getDropColumnsQueries();
        if (statements.isEmpty()) {
            return false;
        }
        database.tryExecuteSchemaChange(statements);
        columns.removeAll(java.util.Arrays.asList(dropped));
        return true;
    }

    /**
     * Applies the whole migration: creates the table, or renames, adds, indexes and drops columns.
     *
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public void update() throws SQLException, Exception {
        update(true, true, true);
    }

    /**
     * Applies the migration.
     *
     * @param create create the table when it does not exist
     * @param add rename and add columns, change column types, {@code NOT NULL}, {@code UNIQUE} and {@code DEFAULT},
     * create missing indexes and drop the indexes removed from the model ({@link #getRemovedIndexes()})
     * @param drop drop the columns removed from the model
     * @return {@code 'C'} when the table was created, {@code 'A'} when it already existed, {@code '0'} when it does
     * not exist and {@code create} is {@code false}
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public char update(boolean create, boolean add, boolean drop) throws SQLException, Exception {
        if (!exists()) {
            if (create) {
                create();
                return 'C';
            }
        } else {
            if (add) {
                renameColumns();
                changeTypes(); // before adding columns: a failed conversion stops the migration early
                changeFlags();
                alterColumns();
                createIndexes();
                dropRemovedIndexes();
            }
            if (drop) {
                dropColumns();
            }
            return 'A';
        }
        return '0';
    }

    /**
     * Creates the table with every known column and its indexes.
     *
     * @return {@code true} when created
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public boolean create() throws SQLException, Exception {
        boolean ok = database.tryExecuteUpdate(getCreateQuery()) != -1;
        if (ok) {
            exists = true;
            for (Column column : columns) {
                column.setExists(true);
            }
            createIndexes();
        }
        return ok;
    }

    /**
     * Drops the table.
     *
     * @return {@code true} when dropped
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public boolean dropTable() throws SQLException, Exception {

        boolean ok = database.tryExecuteUpdate(getDropTableQuery()) != -1;
        if (ok) {
            exists = false;
            for (Column column : columns) {
                column.setExists(false);
            }
        }
        return ok;
    }

    /**
     * Returns whether the table exists.
     *
     * @return the flag
     * @throws SQLException declared for compatibility
     */
    public boolean exists() throws SQLException {
        return exists;
    }

    /**
     * Adds the columns declared by a model: matches existing columns (also by {@code oldValue}), marks the ones
     * missing from the model as deleted and creates the new ones.
     *
     * @param classe the annotated model class
     * @return the new columns
     */
    public Column[] add(Class< ? extends Model> classe) {
        Field[] fields = ModelUtil.getMigrationColumns(classe);
        List<Column> cols = new ArrayList();
        for (Column column : columns) {
            column.setDeleted(true);
        }
        for (Field field : fields) {
            github.alexozk.database.model.Column col = field.getAnnotation(github.alexozk.database.model.Column.class);
            boolean exist = false;
            Column matched = null;
            for (Column column : columns) {
                if (column.getName().equals(col.value())) {
                    exist = true;
                    matched = column;
                    column.setDeleted(false);
                    if (col.index()) {
                        column.setIndex(true);
                        column.setIndexName(col.indexName().isEmpty()
                                ? "index_" + name + "_" + col.value() : col.indexName());
                    }
                    break;
                }
            }
            if (!exist && !col.oldValue().isEmpty()) {
                for (Column column : columns) {
                    if (column.getName().equals(col.oldValue())) {
                        exist = true;
                        matched = column;
                        column.setDeleted(false);
                        column.setOldValue(col.oldValue());
                        column.setPreviousName(col.oldValue());
                        column.setName(col.value());
                        if (col.index()) {
                            column.setIndex(true);
                            column.setIndexName(col.indexName().isEmpty()
                                    ? "index_" + name + "_" + col.value() : col.indexName());
                        }
                        break;
                    }
                }
            }
            if (!exist) {
                cols.add(Column.fieldToColumn(this, database, field));
            } else if (matched.exists()) {
                // definition the model expects, kept aside to detect type changes
                Column target = Column.fieldToColumn(this, database, field);
                if (target != null) {
                    columns.remove(target);
                    matched.setTarget(target);
                }
            }
        }
        return cols.toArray(new Column[cols.size()]);
    }

    /**
     * Returns the database of the table.
     *
     * @return the database
     */
    public Database getDatabase() {
        return database;
    }

    /**
     * Changes the database (and dialect) of the table. Columns added with the type methods ({@link #string},
     * {@link #bigserial}, {@link #datetime}...) take the types of the new dialect, and every column is quoted the
     * new way; types given as text ({@link #custom(String, String)}) or read from the database are kept as they are.
     *
     * @param database the database
     */
    public void setDatabase(Database database) {
        this.database = database;
        this.migration = database.getDialect();
        for (Column column : columns) {
            column.setDialect(migration);
            if (column.getTarget() != null) {
                column.getTarget().setDialect(migration);
            }
        }
    }

    /**
     * Reads every row of the table.
     *
     * @return one JSON object per row, or {@code null} on error
     */
    public JsonArray getAllRow() {
        return database.query().table(name).getAsJsonArray();
    }

    /**
     * Reads every row of the table with the column labels.
     *
     * @return {@code {"head": [...], "body": [...]}}, or {@code null} on error
     */
    public JsonObject getAllData() {
        return database.query().table(name).getAsJsonObject();
    }

    /**
     * Exports every row as one INSERT statement with escaped literals.
     *
     * @return the statement, or {@code null} when the table is empty or cannot be read
     */
    public String getInsertSql() {
        return database.query().table(name).getAsInsertSql();
    }

}
