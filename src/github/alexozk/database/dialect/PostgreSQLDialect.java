package github.alexozk.database.dialect;

import github.alexozk.database.migration.Column;
import github.alexozk.database.migration.Table;

import github.alexozk.database.query.CreatedClause;
import github.alexozk.database.query.QueryType;
import github.alexozk.database.query.RenderedClause;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * PostgreSQL dialect: double-quote quoting, {@code SERIAL}/{@code BIGSERIAL}, {@code TIMESTAMP}, {@code BYTEA},
 * {@code ILIKE}, {@code SIMILAR TO} and regular-expression operators, and {@code DROP TABLE ... CASCADE}.
 *
 * @author alexo
 */
public class PostgreSQLDialect implements Dialect {

    /**
     * Creates the dialect. A {@link github.alexozk.database.PostgreSQL} database already provides one through {@code getDialect()}.
     */
    public PostgreSQLDialect() {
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
    public RenderedClause limitForOffset(QueryType type) {
        java.util.Objects.requireNonNull(type, "type");
        return new RenderedClause("");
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

    /** Operators accepted in conditions; anything else is refused (see {@link #allowsOperator(String)}). */
    private static final String[] OPERATORS = {
        "=", "<>", ">", "<", ">=", "<=", "LIKE", "NOT LIKE", "ILIKE", "NOT ILIKE", "BETWEEN", "IS",
        "IS NULL", "IS NOT NULL", "IN", "NOT IN", "SIMILAR TO", "~", "~*",
        "!~", "!~*"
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
        return "TIMESTAMP";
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
        return "BIGSERIAL";
    }

    @Override
    public String serial() {
        return "SERIAL";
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
        return "SMALLINT";
    }

    @Override
    public String dropTable(String table) {
        return "DROP TABLE IF EXISTS " + Dialect.quoteName(this, table) + " CASCADE";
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
    public String increment() {
        return null;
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
        switch (typeName) {
            case "text": {
                return "TEXT";
            }
            case "serial": {
                return "SERIAL";
            }
            case "bigsrial": {
                return "BIGSERIAL";
            }
        }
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
        if (!("serial".equals(typeName) || "bigserial".equals(typeName))) {
            col.autoincrement(autoincrement);
            col.setDefaultValue(defaultValue);
            col.foreignKey(foreignTable, foreignColumn);
        }
        return col;
    }

    @Override
    public String addColumn(Table table, Column[] cols) {
        StringBuilder sb = new StringBuilder();
        sb.append("ALTER TABLE ");
        sb.append(Dialect.quoteName(this, table.getName()));
        boolean first = true;
        for (Column col : cols) {
            if (first) {
                first = false;
            } else {
                sb.append(",");
            }
            sb.append("\nADD ");
            sb.append("COLUMN ");
            sb.append(col.toString());
        }
        sb.append(";");
        return sb.toString();
    }

    @Override
    public String dropColumn(Table table, Column[] cols) {
        StringBuilder sb = new StringBuilder();
        sb.append("ALTER TABLE ");
        sb.append(Dialect.quoteName(this, table.getName()));
        boolean first = true;
        for (Column col : cols) {
            if (first) {
                first = false;
            } else {
                sb.append(",");
            }
            sb.append("\nDROP COLUMN ");
            sb.append(Dialect.quoteName(this, col.getName()));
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
        return "\"";
    }

    @Override
    public boolean sameType(String declared, String target) {
        return Dialect.sameCanonicalType(declared, target);
    }

    /**
     * {@code ALTER COLUMN ... TYPE}. Character targets use the assignment cast, so a value that does not fit makes
     * the migration fail instead of being truncated; other targets add {@code USING column::type}. A model default
     * is dropped before and restored after the change.
     */
    @Override
    public String[] changeColumnType(Table table, Column column) {
        Column target = column.getTarget();
        String quoted = Dialect.quoteName(this, column.getName());
        String prefix = "ALTER TABLE " + Dialect.quoteName(this, table.getName()) + " ALTER COLUMN " + quoted;
        String type = target.getType();
        String canonical = Dialect.canonicalType(type);
        boolean text = canonical != null
                && (canonical.startsWith("VARCHAR") || canonical.startsWith("CHAR") || "TEXT".equals(canonical));
        List<String> sql = new ArrayList<>();
        if (target.getDefaultValue() != null) {
            sql.add(prefix + " DROP DEFAULT");
        }
        sql.add(prefix + " TYPE " + type + (text ? "" : " USING " + quoted + "::" + type));
        if (target.getDefaultValue() != null) {
            sql.add(prefix + " SET DEFAULT " + target.getDefaultValue());
        }
        return sql.toArray(new String[0]);
    }

    /**
     * {@code ALTER COLUMN ... SET/DROP NOT NULL} and {@code SET/DROP DEFAULT}; {@code UNIQUE} is added as a constraint
     * and removed by dropping the constraint (or the unique index) that the database reported.
     */
    @Override
    public String[] changeColumnFlags(Table table, Column column) {
        Column target = column.getTarget();
        String quotedTable = Dialect.quoteName(this, table.getName());
        String prefix = "ALTER TABLE " + quotedTable + " ALTER COLUMN " + Dialect.quoteName(this, column.getName());
        List<String> sql = new ArrayList<>();
        if (column.isNotnullChanged()) {
            sql.add(prefix + (target.isNotnull() ? " SET NOT NULL" : " DROP NOT NULL"));
        }
        if (column.isDefaultChanged()) {
            sql.add(prefix + (target.getDefaultValue() == null ? " DROP DEFAULT" : " SET DEFAULT " + target.getDefaultValue()));
        }
        if (column.isUniqueChanged()) {
            if (target.isUnique()) {
                sql.add("ALTER TABLE " + quotedTable + " ADD CONSTRAINT "
                        + Dialect.quoteName(this, table.getName() + "_" + column.getName() + "_key")
                        + " UNIQUE (" + Dialect.quoteName(this, column.getName()) + ")");
            } else if (column.getUniqueIndexName() != null) {
                String index = Dialect.quoteName(this, column.getUniqueIndexName());
                sql.add("ALTER TABLE " + quotedTable + " DROP CONSTRAINT IF EXISTS " + index);
                sql.add("DROP INDEX IF EXISTS " + index);
            }
        }
        return sql.toArray(new String[0]);
    }

    @Override
    public String doublePrecision() {
        return "DOUBLE PRECISION";
    }

    /**
     * Single quotes are doubled. A text with a backslash is written as {@code E'...'} with the backslashes doubled:
     * a plain {@code '...'} would be read differently when the server runs with
     * {@code standard_conforming_strings = off}, where the backslash escapes the next character.
     */
    @Override
    public String stringLiteral(String value) {
        String quoted = value.replace("'", "''");
        return value.indexOf('\\') < 0 ? "'" + quoted + "'" : "E'" + quoted.replace("\\", "\\\\") + "'";
    }

    /** {@code decode(..., 'hex')} produces a BYTEA whatever {@code standard_conforming_strings} is set to. */
    @Override
    public String binaryLiteral(byte[] value) {
        return "decode('" + Dialect.hex(value) + "', 'hex')";
    }

    /** The quoted words, which PostgreSQL converts to {@code double precision}, {@code real} or {@code numeric}. */
    @Override
    public String nonFiniteLiteral(double value) {
        return stringLiteral(Double.isNaN(value) ? "NaN" : value > 0 ? "Infinity" : "-Infinity");
    }

    @Override
    public String byteArray() {
        return "BYTEA";
    }

    @Override
    public String blob() {
        return "BYTEA";
    }
}
