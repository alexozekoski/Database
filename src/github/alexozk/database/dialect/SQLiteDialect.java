package github.alexozk.database.dialect;

import github.alexozk.database.migration.Column;
import github.alexozk.database.migration.Table;

import github.alexozk.database.query.CreatedClause;
import java.util.Locale;

import github.alexozk.database.query.QueryType;
import github.alexozk.database.query.RenderedClause;

/**
 * SQLite dialect: double-quote quoting, {@code INTEGER PRIMARY KEY AUTOINCREMENT}, {@code GLOB}, {@code REGEXP} and
 * {@code MATCH} operators and {@code LIMIT -1} for OFFSET-only queries. CREATE/DROP DATABASE are not supported.
 *
 * @author alexo
 */
public class SQLiteDialect implements Dialect {

    /**
     * Creates the dialect. A {@link github.alexozk.database.SQLite} database already provides one through {@code getDialect()}.
     */
    public SQLiteDialect() {
    }

    @Override
    public RenderedClause where(CreatedClause clause, QueryType type) {
        return Dialect.where(this, clause, type);
    }

    @Override
    public RenderedClause column(CreatedClause clause, QueryType type) {
        return Dialect.identifier(this, clause, type, true);
    }

    @Override
    public RenderedClause column(String column, QueryType type) {
        return column(new CreatedClause(column, "=", new Object[0]), type);
    }

    @Override
    public RenderedClause set(CreatedClause clause, QueryType type) {
        return Dialect.set(this, clause, type);
    }

    @Override
    public RenderedClause set(String column, Object value, QueryType type) {
        return set(new CreatedClause(column, "=", new Object[]{value}), type);
    }

    @Override
    public RenderedClause join(CreatedClause clause, QueryType type) {
        return Dialect.raw(clause, type);
    }

    @Override
    public RenderedClause join(String joinType, String table,
            String localColumn, String foreignColumn, QueryType type) {
        return Dialect.join(this, joinType, table, localColumn, foreignColumn, type);
    }

    @Override
    public RenderedClause groupBy(CreatedClause clause, QueryType type) {
        return Dialect.identifier(this, clause, type, false);
    }

    @Override
    public RenderedClause groupBy(String column, QueryType type) {
        return groupBy(new CreatedClause(column, "=", new Object[0]), type);
    }

    @Override
    public RenderedClause orderBy(CreatedClause clause, QueryType type) {
        return Dialect.orderBy(this, clause, type);
    }

    @Override
    public RenderedClause orderBy(String column, String direction, QueryType type) {
        return orderBy(new CreatedClause(column, direction, new Object[0]), type);
    }

    @Override
    public RenderedClause limit(long value, QueryType type) {
        return Dialect.pagination(value, type);
    }

    @Override
    public RenderedClause offset(long value, QueryType type) {
        return Dialect.pagination(value, type);
    }

    @Override
    public boolean allowsOperator(String operator) {
        if (operator == null) {
            return false;
        }
        for (String allowed : operators()) {
            if (allowed != null && allowed.equalsIgnoreCase(operator)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String normalizeOperator(String operator) {
        if (operator == null) {
            return "=";
        }
        String value = operator.trim().toUpperCase(Locale.ROOT);
        if ("!=".equals(value)) {
            value = "<>";
        }
        if (!allowsOperator(value)) {
            throw new IllegalArgumentException("Unsupported SQL operator: " + operator);
        }
        return value;
    }

    @Override
    public RenderedClause limitForOffset(QueryType type) {
        java.util.Objects.requireNonNull(type, "type");
        return new RenderedClause("-1");
    }

    /** Operators accepted in conditions; anything else is refused (see {@link #allowsOperator(String)}). */
    private static final String[] OPERATORS = {
        "=", "<>", ">", "<", ">=", "<=", "LIKE", "NOT LIKE", "GLOB", "BETWEEN", "IS",
        "IS NULL", "IS NOT NULL", "IN", "NOT IN", "REGEXP", "MATCH"
    };

    @Override
    public String varchar(int size) {
        return "VARCHAR(" + size + ")";
    }

    @Override
    public String text() {
        return "TEXT";
    }

    @Override
    public String date() {
        return "DATE";
    }

    @Override
    public String datetime() {
        return "DATETIME";
    }

    @Override
    public String time() {
        return "TIME";
    }

    @Override
    public String decimal(int d, int n) {
        return "DECIMAL(" + d + "," + n + ")";
    }

    @Override
    public String decimal() {
        return "DECIMAL";
    }

    @Override
    public String numeric(int d, int n) {
        return "NUMERIC(" + d + "," + n + ")";
    }

    @Override
    public String numeric() {
        return "NUMERIC";
    }

    @Override
    public String bigserial() {
        return "INTEGER";
    }

    @Override
    public String serial() {
        return "INTEGER";
    }

    @Override
    public String bigint() {
        return "BIGINT";
    }

    @Override
    public String integer() {
        return "INTEGER";
    }

    @Override
    public String booleano() {
        return "BOOLEAN";
    }

    @Override
    public String character(int size) {
        return "CHAR(" + size + ")";
    }

    @Override
    public String smallint() {
        return "INTEGER";
    }

    @Override
    public String dropTable(String table) {
        return "DROP TABLE IF EXISTS " + Dialect.quoteName(this, table);
    }

    @Override
    public String createTable(String table) {
        return "CREATE TABLE " + Dialect.quoteName(this, table);
    }

    @Override
    public String createDatabase(String database) {
        return null;
    }

    @Override
    public String dropDatabase(String database) {
        return null;
    }

    @Override
    public String increment() {
        return "AUTOINCREMENT";
    }

    @Override
    public String createIndex(String index, String table, String... columns) {
        return Dialect.createIndex(this, index, table, columns);
    }

    @Override
    public String dropIndex(String index, String table, String... columns) {
        return "DROP INDEX " + Dialect.quoteName(this, index);
    }

    @Override
    public String[] operators() {
        return OPERATORS;
    }

    @Override
    public String castTypeSQL(String column, String type, String typeName, int dataType, long size, long precision, long decimal, boolean nullable, boolean autoincrement, String defaultValue) {
        String dt = java.sql.JDBCType.valueOf(dataType).getName();
        switch (dataType) {
            case java.sql.Types.VARCHAR: {
                return dt + "(" + size + ")";
            }
            default: {
                return dt;
            }
        }
    }

    @Override
    public Column castTypeSQL(String column, String type, String typeName, int dataType, long size, long precision, long decimal, boolean nullable, boolean autoincrement, String defaultValue, String foreignTable, String foreignColumn) {
        Column col = new Column(column, castTypeSQL(column, type, typeName, dataType, size, precision, decimal, nullable, autoincrement, defaultValue), this, true);
        col.nullable(nullable);
        col.autoincrement(autoincrement);
        col.setDefaultValue(defaultValue);
        col.foreignKey(foreignTable, foreignColumn);
        return col;
    }

    @Override
    public String addColumn(Table table, Column[] cols) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Column col : cols) {
            if (first) {
                first = false;
            } else {
                sb.append("\n");
            }
            sb.append("ALTER TABLE ");
            sb.append(Dialect.quoteName(this, table.getName()));
            sb.append("\nADD COLUMN ");
            sb.append(col.toString());
            sb.append(";");
        }
        return sb.toString();
    }

    @Override
    public String dropColumn(Table table, Column[] cols) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Column col : cols) {
            if (first) {
                first = false;
            } else {
                sb.append("\n");
            }
            sb.append("ALTER TABLE ");
            sb.append(Dialect.quoteName(this, table.getName()));
            sb.append(" DROP COLUMN ");
            sb.append(Dialect.quoteName(this, col.getName()));
            sb.append(";");
        }
        return sb.toString();
    }

    @Override
    public String renameColumn(Table table, Column column) {
        return Dialect.renameColumn(this, table, column);
    }

    @Override
    public String carrot() {
        return "\"";
    }

    /** SQLite stores any value in any column: only a change of type affinity matters. */
    @Override
    public boolean sameType(String declared, String target) {
        return declared == null || target == null
                || Dialect.sqliteAffinity(declared).equals(Dialect.sqliteAffinity(target));
    }

    /** SQLite has no ALTER COLUMN TYPE: the table is rebuilt by {@code SQLite.getRebuildTableQueries}. */
    @Override
    public String[] changeColumnType(Table table, Column column) {
        return null;
    }

    /**
     * SQLite cannot alter {@code NOT NULL} or {@code DEFAULT}, so those changes return {@code null} and the table is
     * rebuilt by {@code SQLite.getRebuildFlagsQueries}. {@code UNIQUE} alone is changed with a unique index, unless
     * the column is unique through a constraint of the table ({@code sqlite_autoindex_...}), which also needs a
     * rebuild.
     */
    @Override
    public String[] changeColumnFlags(Table table, Column column) {
        if (column.isNotnullChanged() || column.isDefaultChanged() || column.isListForeignKeyStale()) {
            return null;
        }
        if (!column.isUniqueChanged()) {
            return new String[0];
        }
        if (column.getTarget().isUnique()) {
            return new String[]{"CREATE UNIQUE INDEX " + Dialect.quoteName(this, table.getName() + "_" + column.getName() + "_key")
                + " ON " + Dialect.quoteName(this, table.getName()) + " (" + Dialect.quoteName(this, column.getName()) + ")"};
        }
        String index = column.getUniqueIndexName();
        if (index == null || index.startsWith("sqlite_autoindex_")) {
            return null;
        }
        return new String[]{"DROP INDEX " + Dialect.quoteName(this, index)};
    }

    @Override
    public String doublePrecision() {
        return "DOUBLE PRECISION";
    }

    /** Single quotes are doubled. */
    @Override
    public String stringLiteral(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    @Override
    public String binaryLiteral(byte[] value) {
        return "X'" + Dialect.hex(value) + "'";
    }

    /** SQLite stores NaN as NULL and reads {@code 9e999} as infinity. */
    @Override
    public String nonFiniteLiteral(double value) {
        return Double.isNaN(value) ? "null" : value > 0 ? "9e999" : "-9e999";
    }

    @Override
    public String byteArray() {
        return "BLOB";
    }

    @Override
    public String blob() {
        return "BLOB";
    }
}
