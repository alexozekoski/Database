package github.alexozk.database.dialect;

import github.alexozk.database.migration.Column;
import github.alexozk.database.migration.Table;

import github.alexozk.database.query.CreatedClause;
import java.util.Locale;

import github.alexozk.database.query.QueryType;
import github.alexozk.database.query.RenderedClause;

/**
 * MySQL dialect: backtick quoting, {@code INT}/{@code BIGINT} with {@code AUTO_INCREMENT}, {@code DATETIME},
 * {@code BLOB}, {@code REGEXP}/{@code RLIKE} operators and {@code LIMIT 18446744073709551615} for OFFSET-only queries.
 *
 * @author alexo
 */
public class MySQLDialect implements Dialect {

    /**
     * Creates the dialect. A {@link github.alexozk.database.MySQL} database already provides one through {@code getDialect()}.
     */
    public MySQLDialect() {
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
        return new RenderedClause("18446744073709551615");
    }

    /** Operators accepted in conditions; anything else is refused (see {@link #allowsOperator(String)}). */
    private static final String[] OPERATORS = {
        "=", "<>", ">", "<", ">=", "<=", "LIKE", "NOT LIKE", "BETWEEN", "IS",
        "IS NULL", "IS NOT NULL", "IN", "NOT IN", "REGEXP", "RLIKE"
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
        return "BIGINT";
    }

    @Override
    public String serial() {
        return "INT";
    }

    @Override
    public String bigint() {
        return "BIGINT";
    }

    @Override
    public String integer() {
        return "INT";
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
        return "SMALLINT";
    }

    @Override
    public String increment() {
        return "AUTO_INCREMENT";
    }

    @Override
    public String byteArray() {
        return "BLOB";
    }

    @Override
    public String blob() {
        return "BLOB";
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
        return "CREATE DATABASE " + Dialect.quoteName(this, database);
    }

    @Override
    public String dropDatabase(String database) {
        return "DROP DATABASE " + Dialect.quoteName(this, database);
    }

    @Override
    public String createIndex(String index, String table, String... columns) {
        return Dialect.createIndex(this, index, table, columns);
    }

    @Override
    public String dropIndex(String index, String table, String... columns) {
        return "DROP INDEX " + Dialect.quoteName(this, index) + " ON " + Dialect.quoteName(this, table);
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
        sb.append("ALTER TABLE ").append(Dialect.quoteName(this, table.getName()));
        boolean first = true;
        for (Column col : cols) {
            if (!first) {
                sb.append(",");
            }
            first = false;
            sb.append("\nADD COLUMN ").append(col.toString());
        }
        sb.append(";");
        return sb.toString();
    }

    @Override
    public String dropColumn(Table table, Column[] cols) {
        StringBuilder sb = new StringBuilder();
        sb.append("ALTER TABLE ").append(Dialect.quoteName(this, table.getName()));
        boolean first = true;
        for (Column col : cols) {
            if (!first) {
                sb.append(",");
            }
            first = false;
            sb.append("\nDROP COLUMN ").append(Dialect.quoteName(this, col.getName()));
        }
        sb.append(";");
        return sb.toString();
    }

    @Override
    public String renameColumn(Table table, Column column) {
        return Dialect.renameColumn(this, table, column);
    }

    @Override
    public String carrot() {
        return "`";
    }

    @Override
    public boolean sameType(String declared, String target) {
        return Dialect.sameCanonicalType(declared, target);
    }

    /** {@code MODIFY COLUMN} with the type, nullability and default of the model definition. */
    @Override
    public String[] changeColumnType(Table table, Column column) {
        Column target = column.getTarget();
        StringBuilder sb = new StringBuilder("ALTER TABLE ").append(Dialect.quoteName(this, table.getName()))
                .append(" MODIFY COLUMN ").append(Dialect.quoteName(this, column.getName())).append(' ')
                .append(target.getType()).append(target.isNotnull() ? " NOT NULL" : " NULL");
        if (target.getDefaultValue() != null) {
            sb.append(" DEFAULT ").append(target.getDefaultValue());
        }
        return new String[]{sb.toString()};
    }

    /**
     * {@code MODIFY COLUMN} with the type, nullability and default of the model definition; {@code UNIQUE} is added
     * as a constraint and removed with {@code DROP INDEX}.
     */
    @Override
    public String[] changeColumnFlags(Table table, Column column) {
        Column target = column.getTarget();
        String quotedTable = Dialect.quoteName(this, table.getName());
        java.util.List<String> sql = new java.util.ArrayList<>();
        if (column.isNotnullChanged() || column.isDefaultChanged()) {
            StringBuilder sb = new StringBuilder("ALTER TABLE ").append(quotedTable).append(" MODIFY COLUMN ")
                    .append(Dialect.quoteName(this, column.getName())).append(' ').append(target.getType())
                    .append(target.isNotnull() ? " NOT NULL" : " NULL");
            if (target.getDefaultValue() != null) {
                sb.append(" DEFAULT ").append(target.getDefaultValue());
            }
            sql.add(sb.toString());
        }
        if (column.isUniqueChanged()) {
            if (target.isUnique()) {
                sql.add("ALTER TABLE " + quotedTable + " ADD CONSTRAINT "
                        + Dialect.quoteName(this, table.getName() + "_" + column.getName() + "_key")
                        + " UNIQUE (" + Dialect.quoteName(this, column.getName()) + ")");
            } else if (column.getUniqueIndexName() != null) {
                sql.add("ALTER TABLE " + quotedTable + " DROP INDEX " + Dialect.quoteName(this, column.getUniqueIndexName()));
            }
        }
        return sql.toArray(new String[0]);
    }

    @Override
    public String doublePrecision() {
        return "DOUBLE PRECISION";
    }

    @Override
    public String binaryLiteral(byte[] value) {
        return "X'" + Dialect.hex(value) + "'";
    }

    /** MySQL cannot store these values: NULL, as it would read them back. */
    @Override
    public String nonFiniteLiteral(double value) {
        return "null";
    }

    /** MySQL treats the backslash as an escape character inside string literals, so it is doubled too. */
    @Override
    public String stringLiteral(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
    }
}
