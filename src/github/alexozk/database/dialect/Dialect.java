package github.alexozk.database.dialect;

import github.alexozk.database.migration.Column;
import github.alexozk.database.migration.Table;

import github.alexozk.database.query.CreatedClause;
import github.alexozk.database.query.QueryType;
import github.alexozk.database.query.RenderedClause;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * SQL rendering rules of one database engine.
 *
 * <p>The query builder turns every clause into a {@link CreatedClause} and asks the dialect to render it as a
 * {@link RenderedClause}: SQL text with {@code ?} placeholders plus the values to bind. Implementations quote
 * identifiers with {@link #carrot()}, accept only the operators of {@link #operators()}, reject unknown sort
 * directions and join types, and provide the DDL used by migrations.</p>
 *
 * <p>The static methods hold the rendering shared by the bundled dialects ({@link PostgreSQLDialect},
 * {@link MySQLDialect} and {@link SQLiteDialect}).</p>
 *
 * @author alexo
 */
public interface Dialect {

    /**
     * Renders a WHERE predicate.
     *
     * @param clause the predicate (column, operator and values) or a raw fragment
     * @param type the statement being built
     * @return the SQL and its parameters
     * @throws IllegalArgumentException for unknown operators or a wrong number of values
     */
    public RenderedClause where(CreatedClause clause, QueryType type);

    /**
     * Renders a selected column or a raw select expression.
     *
     * @param clause the column clause
     * @param type the statement being built
     * @return the quoted column
     * @throws IllegalArgumentException for an invalid identifier
     */
    public RenderedClause column(CreatedClause clause, QueryType type);

    /**
     * Renders a selected column; {@code table.*} is allowed.
     *
     * @param column the column, optionally qualified by table
     * @param type the statement being built
     * @return the quoted column
     * @throws IllegalArgumentException for an invalid identifier
     */
    public RenderedClause column(String column, QueryType type);

    /**
     * Renders an assignment of an INSERT or UPDATE.
     *
     * @param clause the assignment or a raw expression
     * @param type {@link QueryType#INSERT} or {@link QueryType#UPDATE}
     * @return {@code "column" = ?} for UPDATE, {@code ?} for INSERT
     * @throws IllegalArgumentException for other statement types
     */
    public RenderedClause set(CreatedClause clause, QueryType type);

    /**
     * Renders an assignment of an INSERT or UPDATE.
     *
     * @param column the column
     * @param value the value to bind
     * @param type {@link QueryType#INSERT} or {@link QueryType#UPDATE}
     * @return {@code "column" = ?} for UPDATE, {@code ?} for INSERT
     * @throws IllegalArgumentException for other statement types
     */
    public RenderedClause set(String column, Object value, QueryType type);

    /**
     * Renders a raw JOIN fragment.
     *
     * @param clause the raw join
     * @param type the statement being built
     * @return the SQL and its parameters
     */
    public RenderedClause join(CreatedClause clause, QueryType type);

    /**
     * Renders {@code <joinType> "table" ON "local" = "foreign"}.
     *
     * @param joinType {@code INNER JOIN}, {@code LEFT JOIN} or {@code RIGHT JOIN} (case-insensitive)
     * @param table the joined table
     * @param localColumn the column of the current table, optionally qualified
     * @param foreignColumn the column of the joined table, optionally qualified
     * @param type the statement being built
     * @return the join SQL
     * @throws IllegalArgumentException for other join types
     */
    public RenderedClause join(String joinType, String table,String localColumn, String foreignColumn, QueryType type);

    /**
     * Renders a GROUP BY item.
     *
     * @param clause the column or a raw expression
     * @param type the statement being built
     * @return the SQL and its parameters
     */
    public RenderedClause groupBy(CreatedClause clause, QueryType type);

    /**
     * Renders a GROUP BY column.
     *
     * @param column the column
     * @param type the statement being built
     * @return the quoted column
     */
    public RenderedClause groupBy(String column, QueryType type);

    /**
     * Renders an ORDER BY item.
     *
     * @param clause the column with its direction, or a raw expression
     * @param type the statement being built
     * @return the SQL and its parameters
     * @throws IllegalArgumentException for a direction other than ASC/DESC
     */
    public RenderedClause orderBy(CreatedClause clause, QueryType type);

    /**
     * Renders {@code "column" ASC|DESC}.
     *
     * @param column the column
     * @param direction {@code ASC} or {@code DESC} (case-insensitive)
     * @param type the statement being built
     * @return the SQL
     * @throws IllegalArgumentException for other directions
     */
    public RenderedClause orderBy(String column, String direction, QueryType type);

    /**
     * Renders the LIMIT value.
     *
     * @param value the maximum number of rows
     * @param type must be {@link QueryType#SELECT}
     * @return usually {@code ?} with the value as parameter
     * @throws IllegalArgumentException for negative values or non-SELECT statements
     */
    public RenderedClause limit(long value, QueryType type);

    /**
     * Renders the OFFSET value.
     *
     * @param value the number of rows to skip
     * @param type must be {@link QueryType#SELECT}
     * @return usually {@code ?} with the value as parameter
     * @throws IllegalArgumentException for negative values or non-SELECT statements
     */
    public RenderedClause offset(long value, QueryType type);

    /**
     * Returns the LIMIT used when only an OFFSET was requested ({@code -1} on SQLite, the maximum unsigned value on
     * MySQL), or {@code null} when the database accepts OFFSET alone.
     *
     * @param type the statement being built
     * @return the implicit limit, or {@code null}
     */
    public RenderedClause limitForOffset(QueryType type);

    /**
     * Returns the type of a variable-length string column.
     *
     * @param size the maximum length
     * @return for example {@code VARCHAR(255)}
     */
    public String varchar(int size);

    /**
     * Returns the type of an unbounded text column.
     *
     * @return for example {@code TEXT}
     */
    public String text();

    /**
     * Returns the type of a date column.
     *
     * @return for example {@code DATE}
     */
    public String date();

    /**
     * Returns the type of a date-time column.
     *
     * @return {@code TIMESTAMP} or {@code DATETIME}
     */
    public String datetime();

    /**
     * Returns the type of a time column.
     *
     * @return for example {@code TIME}
     */
    public String time();

    /**
     * Returns the type of a fixed-point decimal column.
     *
     * @param d the total number of digits
     * @param n the digits after the decimal point
     * @return for example {@code DECIMAL(10,2)}
     */
    public String decimal(int d, int n);

    /**
     * Returns the type of a decimal column with the default precision.
     *
     * @return the type
     */
    public String decimal();

    /**
     * Returns the type of a numeric column.
     *
     * @param d the total number of digits
     * @param n the digits after the decimal point
     * @return for example {@code NUMERIC(8,3)}
     */
    public String numeric(int d, int n);

    /**
     * Returns the type of a numeric column with the default precision.
     *
     * @return the type
     */
    public String numeric();

    /**
     * Returns the type of a {@code double}/{@code float} column: an 8-byte binary floating point number that keeps
     * every {@code Double} value exactly.
     *
     * @return the type, for example {@code DOUBLE PRECISION}
     */
    public String doublePrecision();

    /**
     * Returns the type of a 64-bit auto-generated key.
     *
     * @return for example {@code BIGSERIAL}
     */
    public String bigserial();

    /**
     * Returns the type of a 32-bit auto-generated key.
     *
     * @return for example {@code SERIAL}
     */
    public String serial();

    /**
     * Returns the type of a 64-bit integer column.
     *
     * @return the type
     */
    public String bigint();

    /**
     * Returns the type of a 32-bit integer column.
     *
     * @return the type
     */
    public String integer();

    /**
     * Returns the type of a boolean column.
     *
     * @return the type
     */
    public String booleano();

    /**
     * Returns the type of a fixed-length character column.
     *
     * @param size the length
     * @return for example {@code CHAR(1)}
     */
    public String character(int size);

    /**
     * Returns the type of a 16-bit integer column.
     *
     * @return the type
     */
    public String smallint();

    /**
     * Returns the keyword added to auto-incremented columns.
     *
     * @return for example {@code AUTO_INCREMENT}, or {@code null} when not needed
     */
    public String increment();

    /**
     * Returns the type used for {@code byte[]} fields.
     *
     * @return {@code BYTEA} or {@code BLOB}
     */
    public String byteArray();

    /**
     * Returns the type of a binary large object column.
     *
     * @return the type
     */
    public String blob();

    /**
     * Returns the statement that drops a table if it exists.
     *
     * @param table the table name
     * @return the DROP TABLE statement
     */
    public String dropTable(String table);

    /**
     * Returns the beginning of a CREATE TABLE statement (without the column list).
     *
     * @param table the table name
     * @return {@code CREATE TABLE "table"}
     */
    public String createTable(String table);

    /**
     * Returns the statement that creates a database.
     *
     * @param database the database name
     * @return the statement, or {@code null} when not supported
     */
    public String createDatabase(String database);

    /**
     * Returns the statement that drops a database.
     *
     * @param database the database name
     * @return the statement, or {@code null} when not supported
     */
    public String dropDatabase(String database);

    /**
     * Returns the statement that creates an index.
     *
     * @param index the index name
     * @param table the table name
     * @param columns the indexed columns
     * @return the CREATE INDEX statement
     */
    public String createIndex(String index, String table, String... columns);

    /**
     * Quotes an identifier with the dialect quote, doubling any quote inside it.
     *
     * @param dialect the dialect
     * @param name the identifier
     * @return the quoted identifier
     * @throws IllegalArgumentException if the name is empty or contains NUL
     */
    public static String quoteName(Dialect dialect, String name) {
        Objects.requireNonNull(name, "name");
        if (name.isEmpty() || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Identifier cannot be empty or contain NUL");
        }
        String quote = dialect.carrot();
        return quote + name.replace(quote, quote + quote) + quote;
    }

    /**
     * Builds {@code CREATE INDEX "index" ON "table"("c1", "c2")} with every name quoted.
     *
     * @param dialect the dialect
     * @param index the index name
     * @param table the table name
     * @param columns the indexed columns
     * @return the statement
     */
    public static String createIndex(Dialect dialect, String index, String table, String... columns) {
        List<String> names = new ArrayList<>();
        for (String column : columns) {
            names.add(quoteName(dialect, column));
        }
        return "CREATE INDEX " + quoteName(dialect, index) + " ON "
                + quoteName(dialect, table) + "(" + String.join(", ", names) + ")";
    }

    /**
     * Returns the statement that drops an index.
     *
     * @param index the index name
     * @param table the table name (required by MySQL)
     * @param columns the indexed columns
     * @return the DROP INDEX statement
     */
    public String dropIndex(String index, String table, String... columns);

    /**
     * Returns the comparison operators accepted in WHERE clauses.
     *
     * @return the upper-case operators
     */
    public String[] operators();

    /**
     * Returns whether an operator is accepted (case-insensitive, surrounding spaces ignored).
     *
     * @param operator the operator
     * @return {@code true} if it is in {@link #operators()}
     */
    public boolean allowsOperator(String operator);

    /**
     * Normalizes an operator: trims, upper-cases and maps {@code !=} to {@code <>}; {@code null} becomes {@code =}.
     *
     * @param operator the operator
     * @return the normalized operator
     * @throws IllegalArgumentException if the operator is not accepted
     */
    public String normalizeOperator(String operator);

    /**
     * Converts JDBC column metadata into a column type of this dialect.
     *
     * @param column the column name
     * @param type the upper-cased type name from metadata
     * @param typeName the type name from metadata
     * @param dataType the {@link java.sql.Types} code
     * @param size the column size
     * @param precision the numeric precision radix
     * @param decimal the number of decimal digits
     * @param nullable whether the column accepts {@code NULL}
     * @param autoincrement whether the column is auto-incremented
     * @param defaultValue the default value expression, or {@code null}
     * @return the SQL type
     */
    public String castTypeSQL(String column, String type, String typeName, int dataType, long size, long precision, long decimal, boolean nullable, boolean autoincrement, String defaultValue);

    /**
     * Converts JDBC column metadata into a migration column that already exists in the database.
     *
     * @param column the column name
     * @param type the upper-cased type name from metadata
     * @param typeName the type name from metadata
     * @param dataType the {@link java.sql.Types} code
     * @param size the column size
     * @param precision the numeric precision radix
     * @param decimal the number of decimal digits
     * @param nullable whether the column accepts {@code NULL}
     * @param autoincrement whether the column is auto-incremented
     * @param defaultValue the default value expression, or {@code null}
     * @param foreignTable the referenced table, or {@code null}
     * @param foreignColumn the referenced column, or {@code null}
     * @return the column
     */
    public Column castTypeSQL(String column, String type, String typeName, int dataType, long size, long precision, long decimal, boolean nullable, boolean autoincrement, String defaultValue, String foreignTable, String foreignColumn);

    /**
     * Returns the statements that add columns to a table.
     *
     * @param table the table
     * @param cols the new columns
     * @return one ALTER TABLE statement per line
     */
    public String addColumn(Table table, Column[] cols);

    /**
     * Returns whether a column declared as {@code declared} in the database already has the type {@code target}
     * generated from the model. Types the comparison does not know are treated as equal, so a migration never
     * alters them.
     *
     * @param declared the type from the database catalog (see {@link Column#getNativeType()})
     * @param target the type generated from the model
     * @return {@code true} when no type change is needed
     */
    public boolean sameType(String declared, String target);

    /**
     * Returns the statements that change an existing column to the type of its model definition
     * ({@link Column#getTarget()}).
     *
     * @param table the table
     * @param column the existing column
     * @return the statements, or {@code null} when the engine cannot alter a column type and the table has to be
     * rebuilt instead
     */
    public String[] changeColumnType(Table table, Column column);

    /**
     * Returns the statements that give an existing column the {@code NOT NULL}, {@code UNIQUE} and {@code DEFAULT}
     * of its model definition ({@link Column#getTarget()}); only the flags reported by
     * {@link Column#isNotnullChanged()}, {@link Column#isUniqueChanged()} and {@link Column#isDefaultChanged()} are
     * changed. {@code UNIQUE} is added as a constraint (or a unique index) named {@code <table>_<column>_key}.
     *
     * @param table the table
     * @param column the existing column
     * @return the statements, or {@code null} when the engine cannot alter those flags and the table has to be rebuilt
     * instead
     */
    public String[] changeColumnFlags(Table table, Column column);

    /**
     * Returns the statements that drop columns from a table (SQLite needs 3.35 or newer).
     *
     * @param table the table
     * @param cols the columns to drop
     * @return one ALTER TABLE statement per line
     */
    public String dropColumn(Table table, Column[] cols);

    /**
     * Returns the statement that renames a column from {@link Column#getOldValue()} to {@link Column#getName()}.
     *
     * @param table the table
     * @param column the renamed column
     * @return the ALTER TABLE ... RENAME COLUMN statement
     */
    public String renameColumn(Table table, Column column);

    /**
     * Builds {@code ALTER TABLE "t" RENAME COLUMN "old" TO "new";} with every name quoted.
     *
     * @param dialect the dialect
     * @param table the table
     * @param column the renamed column
     * @return the statement
     */
    public static String renameColumn(Dialect dialect, Table table, Column column) {
        String quote = dialect.carrot();
        String tableName = table.getName().replace(quote, quote + quote);
        String oldValue = column.getOldValue().replace(quote, quote + quote);
        String newName = column.getName().replace(quote, quote + quote);
        return "ALTER TABLE " + quote + tableName + quote + " RENAME COLUMN "
                + quote + oldValue + quote + " TO " + quote + newName + quote + ";";
    }

    /**
     * Returns the identifier quote character of this dialect.
     *
     * @return {@code "} or {@code `}
     */
    public String carrot();

    /**
     * Renders a string as an SQL literal for exported scripts ({@code getAsInsertSql}).
     *
     * @param value the text
     * @return the quoted literal
     */
    public String stringLiteral(String value);

    /**
     * Renders binary data as an SQL literal for exported scripts ({@code getAsInsertSql}).
     *
     * @param value the bytes
     * @return the literal, for example {@code X'00ff'}
     */
    public String binaryLiteral(byte[] value);

    /**
     * Renders {@code NaN}, {@code Infinity} or {@code -Infinity} as an SQL literal for exported scripts
     * ({@code getAsInsertSql}).
     *
     * @param value a double that is not finite
     * @return the literal, for example {@code 'NaN'}
     */
    public String nonFiniteLiteral(double value);

    /**
     * Canonical form of a SQL type, used to compare the declaration read from a database catalog with the type
     * generated from a model across engines: synonyms are unified ({@code int4}, {@code INT} and {@code INTEGER};
     * {@code float8} and {@code DOUBLE PRECISION}; {@code DATETIME} and {@code timestamp without time zone}), display
     * widths and time precisions are ignored, lengths of character types and precision/scale of decimals are kept.
     *
     * @param type the type, for example {@code character varying(80)}
     * @return the canonical type, for example {@code VARCHAR(80)}, or {@code null} when the type is not known
     */
    public static String canonicalType(String type) {
        if (type == null) {
            return null;
        }
        String text = type.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        String params = "";
        String base = text;
        int open = text.indexOf('(');
        if (open >= 0) {
            int close = text.indexOf(')', open);
            if (close < 0) {
                return null;
            }
            params = text.substring(open + 1, close).replace(" ", "");
            base = (text.substring(0, open) + " " + text.substring(close + 1)).trim().replaceAll("\\s+", " ");
        }
        switch (base) {
            case "SMALLINT":
            case "INT2":
                return "SMALLINT";
            case "INT":
            case "INTEGER":
            case "INT4":
            case "SERIAL":
                return "INTEGER";
            case "BIGINT":
            case "INT8":
            case "BIGSERIAL":
                return "BIGINT";
            case "TINYINT":
                return "1".equals(params) ? "BOOLEAN" : null;
            case "REAL":
            case "FLOAT4":
                return "REAL";
            case "DOUBLE":
            case "DOUBLE PRECISION":
            case "FLOAT8":
                return "DOUBLE";
            case "NUMERIC":
            case "DECIMAL":
                return params.isEmpty() ? "NUMERIC" : "NUMERIC(" + params + ")";
            case "VARCHAR":
            case "CHARACTER VARYING":
                return params.isEmpty() ? "VARCHAR" : "VARCHAR(" + params + ")";
            case "CHAR":
            case "CHARACTER":
            case "BPCHAR":
                return "CHAR(" + (params.isEmpty() ? "1" : params) + ")";
            case "TEXT":
                return "TEXT";
            case "BOOLEAN":
            case "BOOL":
                return "BOOLEAN";
            case "DATE":
                return "DATE";
            case "TIME":
            case "TIME WITHOUT TIME ZONE":
                return "TIME";
            case "TIMESTAMP":
            case "TIMESTAMP WITHOUT TIME ZONE":
            case "DATETIME":
                return "TIMESTAMP";
            case "BYTEA":
            case "BLOB":
                return "BINARY";
            default:
                return null;
        }
    }

    /**
     * Compares two types through {@link #canonicalType(String)}. Unknown types count as equal, and a model type
     * without length or precision ({@code VARCHAR}, {@code NUMERIC}) accepts any length or precision.
     *
     * @param declared the type from the database catalog
     * @param target the type generated from the model
     * @return {@code true} when no type change is needed
     */
    public static boolean sameCanonicalType(String declared, String target) {
        String current = canonicalType(declared);
        String wanted = canonicalType(target);
        if (current == null || wanted == null || current.equals(wanted)) {
            return true;
        }
        return ("NUMERIC".equals(wanted) && current.startsWith("NUMERIC"))
                || ("VARCHAR".equals(wanted) && current.startsWith("VARCHAR"));
    }

    /**
     * Type affinity SQLite derives from a declared type (rules of section 3.1 of the SQLite datatype documentation).
     *
     * @param type the declared type
     * @return {@code INTEGER}, {@code TEXT}, {@code BLOB}, {@code REAL} or {@code NUMERIC}
     */
    public static String sqliteAffinity(String type) {
        String text = type == null ? "" : type.toUpperCase(Locale.ROOT);
        if (text.contains("INT")) {
            return "INTEGER";
        }
        if (text.contains("CHAR") || text.contains("CLOB") || text.contains("TEXT")) {
            return "TEXT";
        }
        if (text.trim().isEmpty() || text.contains("BLOB")) {
            return "BLOB";
        }
        if (text.contains("REAL") || text.contains("FLOA") || text.contains("DOUB")) {
            return "REAL";
        }
        return "NUMERIC";
    }

    /**
     * Hexadecimal digits of binary data.
     *
     * @param value the bytes
     * @return two lower-case digits per byte
     */
    public static String hex(byte[] value) {
        StringBuilder sb = new StringBuilder(value.length * 2);
        for (byte b : value) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    // Shared implementations; instance methods remain implemented by each dialect.
    /**
     * Quotes every part of a dotted name ({@code table.column}); with {@code wildcard} a final {@code *} is kept unquoted.
     *
     * @param dialect the dialect that quotes
     * @param path the dotted name
     * @param wildcard whether {@code table.*} is accepted
     * @return the quoted name
     */
    private static String quotePath(Dialect dialect, String path, boolean wildcard) {
        Objects.requireNonNull(path, "path");
        List<String> parts = splitPath(path);
        List<String> quoted = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            String part = parts.get(i);
            if ("*".equals(part)) {
                if (!wildcard || i != parts.size() - 1) {
                    throw new IllegalArgumentException("Wildcard is only allowed at the end of a selection");
                }
                quoted.add("*");
            } else {
                if (part.isEmpty() || part.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("Identifier cannot be empty or contain NUL");
                }
                String quote = dialect.carrot();
                quoted.add(quote + part.replace(quote, quote + quote) + quote);
            }
        }
        return String.join(".", quoted);
    }

    /**
     * Splits a dotted name into its parts, keeping dots inside quoted parts.
     *
     * @param path the dotted name
     * @return the parts, still quoted as written
     */
    private static List<String> splitPath(String path) {
        List<String> parts = new ArrayList<>();
        StringBuilder part = new StringBuilder();
        char quote = 0;
        boolean closed = false;
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    if (i + 1 < path.length() && path.charAt(i + 1) == quote) {
                        part.append(c);
                        i++;
                    } else {
                        quote = 0;
                        closed = true;
                    }
                } else {
                    part.append(c);
                }
            } else if (c == '.') {
                parts.add(part.toString());
                part.setLength(0);
                closed = false;
            } else if (!closed && part.length() == 0 && (c == '"' || c == '`')) {
                quote = c;
            } else if (closed || c == '"' || c == '`' || c == '\'') {
                throw new IllegalArgumentException("Invalid identifier path: " + path);
            } else {
                part.append(c);
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Unclosed identifier: " + path);
        }
        parts.add(part.toString());
        return parts;
    }

    /**
     * Checks that a clause and its query type are complete before rendering.
     *
     * @param clause the clause
     * @param type the query type
     * @throws NullPointerException when a part is missing
     */
    private static void validate(CreatedClause clause, QueryType type) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(clause, "clause");
        Objects.requireNonNull(clause.getQuery(), "query");
        Objects.requireNonNull(clause.getParameters(), "parameters");
    }

    /**
     * Renders a raw clause as-is (SQL and parameters are copied).
     *
     * @param clause a raw clause
     * @param type the statement being built
     * @return the clause SQL and parameters
     * @throws IllegalArgumentException if the clause is not raw
     */
    public static RenderedClause raw(CreatedClause clause, QueryType type) {
        validate(clause, type);
        if (!clause.isRaw()) {
            throw new IllegalArgumentException("This SQL expression requires a raw CreatedClause");
        }
        return new RenderedClause(clause.getQuery(), clause.getParameters());
    }

    /**
     * Renders a column path such as {@code table.column} or {@code table.*}, or a raw clause as-is.
     *
     * @param dialect the dialect
     * @param clause the identifier clause
     * @param type the statement being built
     * @param wildcard whether {@code *} is allowed as the last part
     * @return the quoted path
     * @throws IllegalArgumentException for invalid identifiers or data parameters
     */
    public static RenderedClause identifier(Dialect dialect, CreatedClause clause,
            QueryType type, boolean wildcard) {
        validate(clause, type);
        if (clause.isRaw()) {
            return raw(clause, type);
        }
        if (clause.getParameters().length != 0) {
            throw new IllegalArgumentException("Identifiers do not accept data parameters");
        }
        return new RenderedClause(quotePath(dialect, clause.getQuery(), wildcard));
    }

    /**
     * Renders a WHERE predicate shared by the bundled dialects.
     *
     * <ul>
     * <li>{@code IS NULL}/{@code IS NOT NULL} take no value; {@code IS} takes a Boolean or {@code null};</li>
     * <li>{@code BETWEEN} takes two values;</li>
     * <li>a list or array becomes {@code IN (?, ...)} ({@code =} and {@code <>} are converted to {@code IN}/{@code NOT IN});
     * an empty {@code IN} renders {@code 1 = 0} and an empty {@code NOT IN} {@code 1 = 1};</li>
     * <li>other operators take exactly one value.</li>
     * </ul>
     *
     * @param dialect the dialect
     * @param clause the predicate or a raw fragment
     * @param type the statement being built
     * @return the SQL and its parameters
     * @throws IllegalArgumentException for unknown operators or a wrong number of values
     */
    public static RenderedClause where(Dialect dialect, CreatedClause clause, QueryType type) {
        validate(clause, type);
        if (clause.isRaw()) {
            return raw(clause, type);
        }
        String column = quotePath(dialect, clause.getQuery(), false);
        String operator = dialect.normalizeOperator(clause.getOperator());
        Object[] supplied = clause.getParameters();
        if ("IS NULL".equals(operator) || "IS NOT NULL".equals(operator)) {
            requireCount(supplied, 0, operator);
            return new RenderedClause(column + " " + operator);
        }
        if ("IS".equals(operator)) {
            requireCount(supplied, 1, operator);
            Object value = supplied[0];
            if (value != null && !(value instanceof Boolean)) {
                throw new IllegalArgumentException("Portable IS predicates require a Boolean or null");
            }
            // PostgreSQL and MySQL require a keyword here, not a JDBC value placeholder.
            String keyword = value == null ? "NULL" : Boolean.TRUE.equals(value) ? "TRUE" : "FALSE";
            return new RenderedClause(column + " IS " + keyword);
        }
        boolean collection = supplied.length == 1 && isCollection(supplied[0]);
        Object[] values = collection ? expand(supplied[0]) : supplied;
        if ("BETWEEN".equals(operator)) {
            requireCount(values, 2, operator);
            return new RenderedClause(column + " BETWEEN ? AND ?", values);
        }
        boolean in = "IN".equals(operator) || "NOT IN".equals(operator);
        if (collection || in || values.length > 1) {
            if ("=".equals(operator)) {
                operator = "IN";
            } else if ("<>".equals(operator)) {
                operator = "NOT IN";
            } else if (!in) {
                throw new IllegalArgumentException("Multiple values require IN, NOT IN or BETWEEN");
            }
            if (values.length == 0) {
                return new RenderedClause("NOT IN".equals(operator) ? "1 = 1" : "1 = 0");
            }
            return new RenderedClause(column + " " + operator + " ("
                    + String.join(", ", Collections.nCopies(values.length, "?")) + ")", values);
        }
        requireCount(values, 1, operator);
        return new RenderedClause(column + " " + operator + " ?", values);
    }

    /**
     * Renders an assignment shared by the bundled dialects.
     *
     * @param dialect the dialect
     * @param clause the assignment or a raw expression
     * @param type {@link QueryType#INSERT} or {@link QueryType#UPDATE}
     * @return {@code "column" = ?} for UPDATE, {@code ?} for INSERT
     * @throws IllegalArgumentException for other statement types or operators
     */
    public static RenderedClause set(Dialect dialect, CreatedClause clause, QueryType type) {
        validate(clause, type);
        if (type != QueryType.INSERT && type != QueryType.UPDATE) {
            throw new IllegalArgumentException("SET requires INSERT or UPDATE");
        }
        if (clause.isRaw()) {
            return raw(clause, type);
        }
        if (!"=".equals(dialect.normalizeOperator(clause.getOperator()))) {
            throw new IllegalArgumentException("Assignments require the = operator");
        }
        requireCount(clause.getParameters(), 1, "SET");
        String column = quotePath(dialect, clause.getQuery(), false);
        return new RenderedClause(type == QueryType.UPDATE ? column + " = ?" : "?",
                clause.getParameters());
    }

    /**
     * Renders an ORDER BY item shared by the bundled dialects.
     *
     * @param dialect the dialect
     * @param clause the column with its direction in the operator, or a raw expression
     * @param type the statement being built
     * @return the SQL
     * @throws IllegalArgumentException for a direction other than ASC/DESC
     */
    public static RenderedClause orderBy(Dialect dialect, CreatedClause clause, QueryType type) {
        validate(clause, type);
        if (clause.isRaw()) {
            return raw(clause, type);
        }
        String direction = clause.getOperator() == null ? "ASC"
                : clause.getOperator().trim().toUpperCase(Locale.ROOT);
        if (!"ASC".equals(direction) && !"DESC".equals(direction)) {
            throw new IllegalArgumentException("Unsupported ORDER BY direction: " + direction);
        }
        return new RenderedClause(identifier(dialect, clause, type, false).getQuery() + " " + direction);
    }

    /**
     * Renders a JOIN shared by the bundled dialects.
     *
     * @param dialect the dialect
     * @param kind {@code INNER JOIN}, {@code LEFT JOIN} or {@code RIGHT JOIN}
     * @param table the joined table
     * @param local the column of the current table
     * @param foreign the column of the joined table
     * @param type the statement being built
     * @return the join SQL
     * @throws IllegalArgumentException for other join types
     */
    public static RenderedClause join(Dialect dialect, String kind, String table,
            String local, String foreign, QueryType type) {
        Objects.requireNonNull(type, "type");
        String normalized = Objects.requireNonNull(kind, "joinType").trim().toUpperCase(Locale.ROOT);
        if (!"INNER JOIN".equals(normalized) && !"LEFT JOIN".equals(normalized)
                && !"RIGHT JOIN".equals(normalized)) {
            throw new IllegalArgumentException("Unsupported JOIN type: " + kind);
        }
        return new RenderedClause(normalized + " " + quotePath(dialect, table, false)
                + " ON " + quotePath(dialect, local, false) + " = " + quotePath(dialect, foreign, false));
    }

    /**
     * Renders a LIMIT or OFFSET value as a bound parameter.
     *
     * @param value the number of rows
     * @param type must be {@link QueryType#SELECT}
     * @return {@code ?} with the value as parameter
     * @throws IllegalArgumentException for negative values or non-SELECT statements
     */
    public static RenderedClause pagination(long value, QueryType type) {
        Objects.requireNonNull(type, "type");
        if (value < 0) {
            throw new IllegalArgumentException("Pagination cannot be negative");
        }
        // All three supported JDBC drivers accept bound values in SELECT pagination.
        if (type != QueryType.SELECT) {
            throw new IllegalArgumentException("Portable pagination requires SELECT");
        }
        return new RenderedClause("?", value);
    }

    /**
     * Checks that an operator received the number of values it needs.
     *
     * @param values the values
     * @param count the number needed
     * @param operator the operator, for the error message
     * @throws IllegalArgumentException when the count differs
     */
    private static void requireCount(Object[] values, int count, String operator) {
        if (values.length != count) {
            throw new IllegalArgumentException(operator + " requires " + count + " parameter(s)");
        }
    }

    /**
     * Whether a value is a list or an array of values ({@code byte[]} is one binary value).
     *
     * @param value the value
     * @return {@code true} for a {@code List} or an array other than {@code byte[]}
     */
    private static boolean isCollection(Object value) {
        return value instanceof List || (value != null && value.getClass().isArray()
                && !(value instanceof byte[]));
    }

    /**
     * Turns a list or an array into the values to bind, one per placeholder.
     *
     * @param value a {@code List} or an array
     * @return the elements
     */
    private static Object[] expand(Object value) {
        if (value instanceof List) {
            return ((List<?>) value).toArray();
        }
        Object[] values = new Object[Array.getLength(value)];
        for (int i = 0; i < values.length; i++) {
            values[i] = Array.get(value, i);
        }
        return values;
    }
}
