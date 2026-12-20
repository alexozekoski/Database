package github.alexozk.database.query;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import github.alexozk.database.Database;
import github.alexozk.database.DatabaseResultset;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.dialect.Dialect;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelUtil;
import java.lang.reflect.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Locale;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Fluent SQL builder bound to a {@link Database}.
 *
 * <p>Every clause is stored as a {@link CreatedClause} and rendered by the database {@link Dialect}, so identifiers
 * are quoted, operators and directions are validated and every value is bound as a {@code ?} parameter. The
 * same instance renders SELECT, INSERT, UPDATE and DELETE statements from its clauses.</p>
 *
 * <pre>{@code
 * JsonArray rows = db.query().table("users")
 *         .select("id", "name")
 *         .where("active", true)
 *         .where("age", ">=", 18)
 *         .orderByDesc("id")
 *         .limit(20).offset(40)
 *         .getAsJsonArray();
 *
 * long updated = db.query().table("users").set("name", "Ana").where("id", 1).tryExecuteUpdate();
 * }</pre>
 *
 * <p>Methods whose name contains {@code Raw} (and {@link CreatedClause#raw(String, Object...)}) insert SQL as
 * written: never put user input in them, only in their parameters.</p>
 *
 * <p>Column and table names are quoted, so they cannot inject SQL, but they are not checked against the table:
 * deciding which columns a client may filter, sort or read is up to the application. For client input,
 * {@code QueryModel.query(JsonObject)} accepts only the selectable columns of the model.</p>
 *
 * <h2>Expressions</h2>
 * <p>{@link #select(String...)}, {@link #orderBy(String, String)} and {@link #groupBy(Object)} also accept simple
 * expressions such as {@code count(*)}, {@code max(id) AS last}, {@code lower(name)} or
 * {@code coalesce(nickname, name) AS label}. They are checked and rendered again with every column name quoted, and
 * may only contain:</p>
 * <ul>
 * <li>calls to {@code count sum avg min max total group_concat string_agg array_agg bool_and bool_or every stddev
 * variance lower upper length char_length character_length octet_length trim ltrim rtrim substr substring replace
 * concat concat_ws left right lpad rpad reverse instr initcap abs round ceil ceiling floor sign mod power sqrt trunc
 * truncate coalesce nullif ifnull greatest least date time datetime julianday strftime unixepoch date_trunc date_part
 * to_char date_format year month day hour minute second now}, with {@code *} or {@code DISTINCT} first where SQL
 * allows it;</li>
 * <li>column names, plain, qualified or quoted;</li>
 * <li>numbers, single-quoted strings without backslashes, parentheses and {@code + - * / %}.</li>
 * </ul>
 * <p>Anything else (subqueries, {@code ;}, comments, {@code CASE}, {@code CAST}, other functions) throws
 * {@link IllegalArgumentException}: use {@link #selectRaw(String...)}, {@link #orderByRaw(String)} or
 * {@link #groupByRaw(String)} for it.</p>
 *
 * @param <T> the concrete builder type returned by the fluent methods
 *
 * @author alexo
 */
public class Query<T extends Query> {

    /** A plain SQL identifier (letters, digits and {@code _}, not starting with a digit). */
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    /** The {@code AS} that separates an expression from its alias in a select entry. */
    private static final Pattern SELECT_AS = Pattern.compile("(?i)\\s+AS\\s+");
    /** A function call such as {@code count(*)} or {@code schema.fn(a, b)}. */
    private static final Pattern SQL_FUNCTION = Pattern.compile("(?i)^[A-Za-z_][A-Za-z0-9_]*(?:\\.[A-Za-z_][A-Za-z0-9_]*)*\\s*\\(.*\\)$");

    /** Columns and expressions of SELECT. */
    private final List<CreatedClause> selects = new ArrayList<>();
    /** Assignments of UPDATE, or columns and values of INSERT. */
    private final List<CreatedClause> sets = new ArrayList<>();
    /** JOIN clauses. */
    private final List<CreatedClause> joins = new ArrayList<>();
    /** GROUP BY entries. */
    private final List<CreatedClause> groups = new ArrayList<>();
    /** ORDER BY entries. */
    private final List<CreatedClause> orders = new ArrayList<>();
    /** WHERE predicates, with their parentheses. */
    private final List<WhereEntry> wheres = new ArrayList<>();
    /** LIMIT, or {@code null} for none. */
    private Long limitValue;
    /** OFFSET, or {@code null} for none. */
    private Long offsetValue;

    /** Which part of the statement a clause belongs to, so the dialect renders it accordingly. */
    private enum Kind {
        /** A column of SELECT. */
        COLUMN,
        /** An assignment of UPDATE or a value of INSERT. */
        SET,
        /** A JOIN. */
        JOIN,
        /** A GROUP BY entry. */
        GROUP,
        /** An ORDER BY entry. */
        ORDER,
        /** A WHERE predicate. */
        WHERE
    }

    /**
     * One WHERE predicate with the parentheses opened right before it and closed right after it, so that two
     * groups at the same depth keep their own parentheses.
     */
    private static final class WhereEntry {
        /** The predicate. */
        private final CreatedClause clause;
        /** {@code AND}, {@code OR}, or {@code null} for the first predicate. */
        private final String prefix;
        /** Parentheses opened right before the predicate. */
        private final int opens;
        /** Parentheses closed right after the predicate. */
        private int closes;

        /**
         * Creates an entry; the parentheses it closes are counted later.
         *
         * @param clause the predicate
         * @param prefix {@code AND}, {@code OR}, or {@code null} for the first predicate
         * @param opens parentheses opened right before it
         */
        private WhereEntry(CreatedClause clause, String prefix, int opens) {
            this.clause = clause;
            this.prefix = prefix;
            this.opens = opens;
        }
    }

    /** Whether the next predicate is the first one, which takes no {@code AND}/{@code OR}. */
    private boolean firstWhere = true;

    /** Database that renders and runs the query. */
    private Database database;

    /** Main table, or {@code null}. */
    private String table = null;

    /** How many parentheses are open in WHERE. */
    private int whereLevel = 0;

    /** Parentheses opened by {@link #openParentheses()} that wait for their first predicate. */
    private int pendingOpens = 0;

    /**
     * Creates a builder without a table.
     *
     * @param database the database that renders and runs the query
     */
    public Query(Database database) {
        this.database = database;
    }

    /**
     * Creates a builder for a table.
     *
     * @param database the database that renders and runs the query
     * @param table the table name
     */
    public Query(Database database, String table) {
        this.database = database;
        this.table = table;
    }

    /**
     * Builds a {@code ?, ?, ...} placeholder list; arrays (except {@code byte[]}) and lists count one placeholder per element.
     *
     * @param values the values
     * @return the placeholders
     */
    public static String buildRawQuery(Object... values) {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Object ob : values) {
            if (ob != null) {
                if (ob.getClass().isArray() && !byte[].class.isInstance(ob)) {
                    int size = Array.getLength(ob);
                    for (int i = 0; i < size; i++) {
                        if (first) {
                            sb.append("?");
                            first = false;
                        } else {
                            sb.append(", ?");
                        }
                    }
                    continue;
                }
                if (List.class.isInstance(ob)) {
                    List l = (List) ob;
                    for (int i = 0; i < l.size(); i++) {
                        if (first) {
                            sb.append("?");
                            first = false;
                        } else {
                            sb.append(", ?");
                        }
                    }
                    continue;
                }
            }
            if (first) {
                sb.append("?");
                first = false;
            } else {
                sb.append(", ?");
            }
        }
        return sb.toString();
    }

    /**
     * Flattens values for {@link #buildRawQuery(Object...)}: arrays (except {@code byte[]}) and lists are expanded.
     *
     * @param values the values
     * @return the flattened parameters
     */
    public static Object[] buildRaw(Object... values) {
        List<Object> list = new ArrayList();
        for (Object ob : values) {
            if (ob != null) {
                if (ob.getClass().isArray() && !byte[].class.isInstance(ob)) {
                    int size = Array.getLength(ob);
                    for (int i = 0; i < size; i++) {
                        list.add(Array.get(ob, i));
                    }
                    continue;
                }
                if (List.class.isInstance(ob)) {
                    List l = (List) ob;
                    for (Object o : l) {
                        list.add(o);
                    }
                    continue;
                }
            }
            list.add(ob);
        }
        return list.toArray();
    }

    /**
     * Returns the LIMIT set on this query.
     *
     * @return the limit, or {@code null}
     */
    protected Long getLimitValue() {
        return limitValue;
    }

    /**
     * Adds GROUP BY columns.
     *
     * @param columns the columns
     * @return this query
     */
    public T groupBy(Object... columns) {
        for (Object column : columns) {
            groupBy(column);
        }
        return (T) this;
    }

    /**
     * Adds selected columns: {@code column}, {@code table.column}, {@code table.*}, {@code column AS alias}, or a
     * simple expression such as {@code count(*)}, {@code max(id) AS last} or {@code lower(name) AS key}.
     *
     * <p>Expressions are limited to the subset described in the class documentation (allowed functions, column
     * names, numbers, quoted strings and {@code + - * / %}); write anything else with {@link #selectRaw(String...)}.</p>
     *
     * @param columns the columns
     * @return this query
     * @throws IllegalArgumentException for an alias that is not a plain name or an expression outside that subset
     */
    public T select(String... columns) {
        Dialect dialect = getDatabase().getDialect();
        for (String column : columns) {
            selects.add(selectClause(java.util.Objects.requireNonNull(column, "column"), dialect));
        }
        return (T) this;
    }

    /**
     * Adds select expressions written as-is. <b>Never pass user input.</b>
     *
     * @param columns the SQL expressions
     * @return this query
     */
    public T selectRaw(String... columns) {
        for (String column : columns) {
            selects.add(CreatedClause.raw(column));
        }
        return (T) this;
    }

    /**
     * Selects {@code "table"."column" AS "alias"} using a model's table.
     *
     * @param table the model class
     * @param column the column
     * @param alias the alias
     * @return this query
     */
    public T selectAs(Class<? extends Model> table, String column, String alias) {
        return selectRaw(parseColumnAs(table, column, alias));
    }

    /**
     * Selects {@code "table"."column" AS "alias"} using the query table.
     *
     * @param column the column
     * @param alias the alias
     * @return this query
     * @throws IllegalStateException when the query has no table
     */
    public T selectAs(String column, String alias) {
        if (table == null || table.isEmpty()) {
            throw new IllegalStateException("Cannot use selectAs without a base table");
        }
        return selectRaw(parseColumnAs(table, column, alias));
    }

    /**
     * Adds a column value for INSERT or UPDATE.
     *
     * @param column the column
     * @param value the value (bound as a parameter)
     * @return this query
     */
    public T set(String column, Object value) {
        sets.add(new CreatedClause(column, "=", new Object[]{value}));
        return (T) this;
    }

    /**
     * Adds a GROUP BY column, a position ({@code 1} for the first selected column) or a simple expression such as
     * {@code lower(city)} (same subset as {@link #select(String...)}).
     *
     * @param column the column name (any object is read through its {@code toString()}), or an {@link Integer},
     * {@link Long}, {@link Short} or {@link Byte} position
     * @return this query
     * @throws IllegalArgumentException for an expression outside the accepted subset
     */
    public T groupBy(Object column) {
        java.util.Objects.requireNonNull(column, "column");
        if (column instanceof Integer || column instanceof Long || column instanceof Short || column instanceof Byte) {
            groups.add(CreatedClause.raw(String.valueOf(((Number) column).longValue())));
            return (T) this;
        }
        String name = column.toString();
        groups.add(isSqlFunctionExpression(name)
                ? CreatedClause.raw(SafeExpression.render(name, getDatabase().getDialect()))
                : new CreatedClause(name, "=", new Object[0]));
        return (T) this;
    }

    /**
     * Adds a GROUP BY expression written as-is. <b>Never pass user input.</b>
     *
     * @param expression the SQL expression
     * @return this query
     */
    public T groupByRaw(String expression) {
        groups.add(CreatedClause.raw(requireText(expression, "expression")));
        return (T) this;
    }

    /**
     * Adds {@code LEFT JOIN} of a model's table on {@code query.local = model.foreign}.
     *
     * @param table the joined model class
     * @param localColumn the column of the query table
     * @param foreignColumn the column of the joined table
     * @return this query
     */
    public T leftJoin(Class table, String localColumn, String foreignColumn) {
        return join("LEFT JOIN", ModelUtil.getTable(table), localColumn, foreignColumn);
    }

    /**
     * Adds {@code RIGHT JOIN} of a model's table (SQLite needs 3.39 or newer).
     *
     * @param table the joined model class
     * @param localColumn the column of the query table
     * @param foreignColumn the column of the joined table
     * @return this query
     */
    public T rightJoin(Class table, String localColumn, String foreignColumn) {
        return join("RIGHT JOIN", ModelUtil.getTable(table), localColumn, foreignColumn);
    }

    /**
     * Adds {@code INNER JOIN} of a model's table on {@code query.local = model.foreign}.
     *
     * @param table the joined model class
     * @param localColumn the column of the query table
     * @param foreignColumn the column of the joined table
     * @return this query
     */
    public T join(Class table, String localColumn, String foreignColumn) {
        return join("INNER JOIN", ModelUtil.getTable(table), localColumn, foreignColumn);
    }

    /**
     * Adds {@code LEFT JOIN table ON query.local = table.foreign}.
     *
     * @param table the joined table
     * @param localColumn the column of the query table
     * @param foreignColumn the column of the joined table
     * @return this query
     */
    public T leftJoin(String table, String localColumn, String foreignColumn) {
        return join("LEFT JOIN", table, localColumn, foreignColumn);
    }

    /**
     * Adds {@code LEFT JOIN} between two model tables.
     *
     * @param localtable the model whose column is on the left side
     * @param foreignTable the joined model
     * @param localColumn the column of {@code localtable}
     * @param foreignColumn the column of {@code foreignTable}
     * @return this query
     */
    public T leftJoin(Class localtable, Class foreignTable, String localColumn, String foreignColumn) {
        return join("LEFT JOIN", ModelUtil.getTable(localtable), ModelUtil.getTable(foreignTable), localColumn, foreignColumn);
    }

    /**
     * Adds {@code RIGHT JOIN table ON query.local = table.foreign}.
     *
     * @param table the joined table
     * @param localColumn the column of the query table
     * @param foreignColumn the column of the joined table
     * @return this query
     */
    public T rightJoin(String table, String localColumn, String foreignColumn) {
        return join("RIGHT JOIN", table, localColumn, foreignColumn);
    }

    /**
     * Adds {@code RIGHT JOIN} between two model tables.
     *
     * @param localtable the model whose column is on the left side
     * @param foreignTable the joined model
     * @param localColumn the column of {@code localtable}
     * @param foreignColumn the column of {@code foreignTable}
     * @return this query
     */
    public T rightJoin(Class localtable, Class foreignTable, String localColumn, String foreignColumn) {
        return join("RIGHT JOIN", ModelUtil.getTable(localtable), ModelUtil.getTable(foreignTable), localColumn, foreignColumn);
    }

    /**
     * Adds {@code INNER JOIN table ON query.local = table.foreign}.
     *
     * <pre>{@code
     * db.query().table("users").join("teams", "team_id", "id");
     * // INNER JOIN "teams" ON "users"."team_id" = "teams"."id"
     * }</pre>
     *
     * @param table the joined table
     * @param localColumn the column of the query table
     * @param foreignColumn the column of the joined table
     * @return this query
     */
    public T join(String table, String localColumn, String foreignColumn) {
        return join("INNER JOIN", table, localColumn, foreignColumn);
    }

    /**
     * Adds a join of the given type on {@code query.local = table.foreign}.
     *
     * @param join {@code INNER}, {@code LEFT} or {@code RIGHT} (with or without {@code JOIN})
     * @param table the joined table
     * @param localColumn the column of the query table
     * @param foreignColumn the column of the joined table
     * @return this query
     */
    public T join(String join, String table, String localColumn, String foreignColumn) {
        return join(join, this.table, table, localColumn, foreignColumn);
    }

    /**
     * Adds a join of the given type between two model tables.
     *
     * @param join {@code INNER}, {@code LEFT} or {@code RIGHT}
     * @param localtable the model whose column is on the left side
     * @param foreignTable the joined model
     * @param localColumn the column of {@code localtable}
     * @param foreignColumn the column of {@code foreignTable}
     * @return this query
     */
    public T join(String join, Class localtable, Class foreignTable, String localColumn, String foreignColumn) {
        return join(join, ModelUtil.getTable(localtable), ModelUtil.getTable(foreignTable), localColumn, foreignColumn);
    }

    /**
     * Adds {@code INNER JOIN} between two model tables.
     *
     * @param localtable the model whose column is on the left side
     * @param foreignTable the joined model
     * @param localColumn the column of {@code localtable}
     * @param foreignColumn the column of {@code foreignTable}
     * @return this query
     */
    public T join(Class localtable, Class foreignTable, String localColumn, String foreignColumn) {
        return join("INNER JOIN", ModelUtil.getTable(localtable), ModelUtil.getTable(foreignTable), localColumn, foreignColumn);
    }

    /**
     * Adds a join of the given type: {@code JOIN foreignTable ON localtable.local = foreignTable.foreign}.
     *
     * @param join {@code INNER}, {@code LEFT} or {@code RIGHT}
     * @param localtable the table on the left side
     * @param foreignTable the joined table
     * @param localColumn the column of {@code localtable}
     * @param foreignColumn the column of {@code foreignTable}
     * @return this query
     */
    public T join(String join, String localtable, String foreignTable, String localColumn, String foreignColumn) {
        return (T) joinRaw(normalizeJoin(join), foreignTable, Query.parseColumn(localtable, localColumn, getDatabase().getDialect()) + " = " + Query.parseColumn(foreignTable, foreignColumn, getDatabase().getDialect()));
    }

    /**
     * Adds {@code INNER JOIN} of a model's table with a raw ON condition. <b>Never pass user input.</b>
     *
     * @param table the joined model class
     * @param query the ON condition
     * @return this query
     */
    public T join(Class table, String query) {
        return joinRaw("INNER JOIN", ModelUtil.getTable(table), query);
    }

    /**
     * Adds {@code LEFT JOIN} of a model's table with a raw ON condition. <b>Never pass user input.</b>
     *
     * @param table the joined model class
     * @param query the ON condition
     * @return this query
     */
    public T leftJoin(Class table, String query) {
        return joinRaw("LEFT JOIN", ModelUtil.getTable(table), query);
    }

    /**
     * Adds {@code RIGHT JOIN} of a model's table with a raw ON condition. <b>Never pass user input.</b>
     *
     * @param table the joined model class
     * @param query the ON condition
     * @return this query
     */
    public T rightJoin(Class table, String query) {
        return joinRaw("RIGHT JOIN", ModelUtil.getTable(table), query);
    }

    /**
     * Adds a join with a raw ON condition. <b>Never pass user input in {@code query}.</b>
     *
     * @param join {@code INNER}, {@code LEFT} or {@code RIGHT}
     * @param table the joined table (quoted)
     * @param query the ON condition
     * @return this query
     */
    public T joinRaw(String join, String table, String query) {
        return join(CreatedClause.raw(normalizeJoin(join) + " "
                + parseColumn(null, table, getDatabase().getDialect()) + " ON " + query));
    }

    /**
     * Adds a raw join clause (typically {@link CreatedClause#raw(String, Object...)}).
     *
     * @param clause the join
     * @return this query
     */
    public T join(CreatedClause clause) {
        joins.add(copy(clause));
        return (T) this;
    }

    /**
     * Adds a raw predicate joined with OR. <b>Use {@code ?} for values, never concatenate input.</b>
     *
     * @param where the SQL predicate
     * @param param the values bound to its placeholders
     * @return this query
     */
    public T orWhereRaw(String where, Object... param) {
        return where("OR", where, "RAW", param, true, true);
    }

    /**
     * Adds a raw predicate joined with AND. <b>Use {@code ?} for values, never concatenate input.</b>
     *
     * <pre>{@code
     * query.whereRaw("LOWER(name) = LOWER(?)", "ANA");
     * }</pre>
     *
     * @param where the SQL predicate
     * @param param the values bound to its placeholders
     * @return this query
     */
    public T whereRaw(String where, Object... param) {
        return where("AND", where, "RAW", param, true, true);
    }

    /**
     * Adds {@code OR column BETWEEN a AND b}.
     *
     * @param column the column
     * @param a the lower bound
     * @param b the upper bound
     * @return this query
     */
    public T orBetween(String column, Object a, Object b) {
        return where("OR", column, "BETWEEN", new Object[]{a, b});
    }

    /**
     * Adds {@code AND column BETWEEN a AND b}.
     *
     * @param column the column
     * @param a the lower bound
     * @param b the upper bound
     * @return this query
     */
    public T between(String column, Object a, Object b) {
        return where("AND", column, "BETWEEN", new Object[]{a, b});
    }

    /**
     * Adds ascending ORDER BY columns.
     *
     * @param columns the columns
     * @return this query
     */
    public T orderBy(String... columns) {
        for (String column : columns) {
            orderBy(column);
        }
        return (T) this;
    }

    /**
     * Adds an ascending ORDER BY column.
     *
     * @param column the column
     * @return this query
     */
    public T orderBy(String column) {
        return orderBy(column, "ASC");
    }

    /**
     * Adds a descending ORDER BY column.
     *
     * @param column the column
     * @return this query
     */
    public T orderByDesc(String column) {
        return orderBy(column, "DESC");
    }

    /**
     * Adds an ascending ORDER BY column.
     *
     * @param column the column
     * @return this query
     */
    public T orderByAsc(String column) {
        return orderBy(column, "ASC");
    }

    /**
     * Adds a descending ORDER BY column of a model's table.
     *
     * @param table the model class
     * @param column the column
     * @return this query
     */
    public T orderByDesc(Class table, String column) {
        return orderBy(parseColumn(table, column), "DESC");
    }

    /**
     * Adds an ascending ORDER BY column of a model's table.
     *
     * @param table the model class
     * @param column the column
     * @return this query
     */
    public T orderByAsc(Class table, String column) {
        return orderBy(parseColumn(table, column), "ASC");
    }

    /**
     * Adds an ORDER BY column or a simple expression such as {@code lower(name)} (same subset as
     * {@link #select(String...)}; use {@link #orderByRaw(String)} for anything else).
     *
     * @param column the column
     * @param order {@code ASC} or {@code DESC} (case-insensitive)
     * @return this query
     * @throws IllegalArgumentException for other directions or an expression outside the accepted subset
     */
    public T orderBy(String column, String order) {
        String direction = normalizeOrder(order);
        orders.add(isSqlFunctionExpression(column)
                ? CreatedClause.raw(SafeExpression.render(column, getDatabase().getDialect()) + " " + direction)
                : new CreatedClause(column, direction, new Object[0]));
        return (T) this;
    }

    /**
     * Adds an ORDER BY expression written as-is, direction included (for example
     * {@code CASE WHEN status = 'open' THEN 0 ELSE 1 END, id DESC}). <b>Never pass user input.</b>
     *
     * @param expression the SQL expression
     * @return this query
     */
    public T orderByRaw(String expression) {
        orders.add(CreatedClause.raw(requireText(expression, "expression")));
        return (T) this;
    }

    /**
     * Sets OFFSET and LIMIT.
     *
     * @param offset the rows to skip
     * @param limit the maximum number of rows
     * @return this query
     */
    public T limit(long offset, long limit) {
        offset(offset);
        return limit(limit);
    }

    /**
     * Sets LIMIT (rendered as a bound parameter).
     *
     * @param value the maximum number of rows
     * @return this query
     */
    public T limit(long value) {
        limitValue = value;
        return (T) this;
    }

    /**
     * Sets OFFSET (rendered as a bound parameter; SQLite and MySQL get an implicit LIMIT).
     *
     * @param value the rows to skip
     * @return this query
     */
    public T offset(long value) {
        offsetValue = value;
        return (T) this;
    }

    /**
     * Uses the table of a model class.
     *
     * @param table the model class
     * @return this query
     */
    public T table(Class table) {
        return table(ModelUtil.getTable(table));
    }

    /**
     * Sets the table.
     *
     * @param table the table name
     * @return this query
     */
    public T table(String table) {
        setTable(table);
        return (T) this;
    }

    /**
     * Adds {@code OR column NOT IN (...)}; an empty list renders {@code 1 = 1}.
     *
     * @param column the column
     * @param value the values
     * @return this query
     */
    public T orWhereNotIn(String column, List value) {
        return where("OR", column, "<>", value);
    }

    /**
     * Adds {@code OR column NOT IN (...)}.
     *
     * @param column the column
     * @param values the values
     * @return this query
     */
    public T orWhereNotInValues(String column, Object... values) {
        return where("OR", column, "<>", values);
    }

    /**
     * Adds {@code AND column NOT IN (...)}; an empty list renders {@code 1 = 1}.
     *
     * @param column the column
     * @param value the values
     * @return this query
     */
    public T whereNotIn(String column, List value) {
        return where(column, "<>", value);
    }

    /**
     * Adds {@code AND column NOT IN (...)} for a list or array value.
     *
     * @param column the column
     * @param value a list or array
     * @return this query
     */
    public T whereNotIn(String column, Object value) {
        return where(column, "<>", value);
    }

    /**
     * Adds {@code AND column NOT IN (...)}.
     *
     * @param column the column
     * @param values the values
     * @return this query
     */
    public T whereNotInValues(String column, Object... values) {
        return where(column, "<>", values);
    }

    /**
     * Adds {@code OR column IN (...)}; an empty list renders {@code 1 = 0}.
     *
     * @param column the column
     * @param value the values
     * @return this query
     */
    public T orWhereIn(String column, List value) {
        return where("OR", column, "=", value);
    }

    /**
     * Adds {@code OR column IN (...)}.
     *
     * @param column the column
     * @param values the values
     * @return this query
     */
    public T orWhereInValues(String column, Object... values) {
        return orWhereValues(column, values);
    }

    /**
     * Adds {@code AND column IN (...)}; an empty list renders {@code 1 = 0}.
     *
     * @param column the column
     * @param value the values
     * @return this query
     */
    public T whereIn(String column, List value) {
        return where(column, value);
    }

    /**
     * Adds {@code AND column IN (...)} for a list or array value.
     *
     * @param column the column
     * @param value a list or array
     * @return this query
     */
    public T whereIn(String column, Object value) {
        return where("AND", column, "=", value);
    }

    /**
     * Adds {@code AND column IN (...)}.
     *
     * @param column the column
     * @param values the values
     * @return this query
     */
    public T whereInValues(String column, Object... values) {
        return where("AND", column, "=", values);
    }

    /**
     * Adds {@code OR column IS NULL} for a column of a model's table.
     *
     * @param table the model class
     * @param column the column
     * @return this query
     */
    public T orIsNull(Class<? extends Model> table, String column) {
        return where("OR", parseColumn(table, column), "IS NULL", null, false, false);
    }

    /**
     * Adds {@code OR column IS NULL}.
     *
     * @param column the column
     * @return this query
     */
    public T orIsNull(String column) {
        return where("OR", column, "IS NULL", null, false, false);
    }

    /**
     * Adds {@code OR column IS NOT NULL}.
     *
     * @param column the column
     * @return this query
     */
    public T orIsNotNull(String column) {
        return where("OR", column, "IS NOT NULL", null, false, false);
    }

    /**
     * Adds {@code AND column IS NOT NULL}.
     *
     * @param column the column
     * @return this query
     */
    public T isNotNull(String column) {
        return where("AND", column, "IS NOT NULL", null, false, false);
    }

    /**
     * Adds {@code AND column IS NOT NULL} for a column of a model's table.
     *
     * @param table the model class
     * @param column the column
     * @return this query
     */
    public T isNotNull(Class<? extends Model> table, String column) {
        return where("AND", parseColumn(table, column), "IS NOT NULL", null, false, false);
    }

    /**
     * Adds {@code OR column IS TRUE|FALSE|NULL}.
     *
     * @param column the column
     * @param value a {@link Boolean} or {@code null}
     * @return this query
     */
    public T orIs(String column, Object value) {
        return where("OR", column, "IS", value);
    }

    /**
     * Adds {@code AND column IS NULL}.
     *
     * @param column the column
     * @return this query
     */
    public T isNull(String column) {
        return where("AND", column, "IS NULL", null, false, false);
    }

    /**
     * Adds {@code AND column IS NULL} for a column of a model's table.
     *
     * @param table the model class
     * @param column the column
     * @return this query
     */
    public T isNull(Class<? extends Model> table, String column) {
        return where("AND", parseColumn(table, column), "IS NULL", null, false, false);
    }

    /**
     * Adds {@code AND column IS TRUE|FALSE|NULL}.
     *
     * @param column the column
     * @param value a {@link Boolean} or {@code null}
     * @return this query
     */
    public T is(String column, Object value) {
        return where(column, "IS", value);
    }

    /**
     * Adds {@code OR column = ?}.
     *
     * @param column the column
     * @param value the value
     * @return this query
     */
    public T orWhere(String column, Object value) {
        return orWhere(column, "=", value);
    }

    /**
     * Adds {@code OR column <operator> ?}.
     *
     * @param column the column
     * @param operator an operator accepted by the dialect
     * @param value the value
     * @return this query
     */
    public T orWhere(String column, String operator, Object value) {
        return where("OR", column, operator, value);
    }

    /**
     * Adds {@code OR column IN (...)}.
     *
     * @param column the column
     * @param values the values
     * @return this query
     */
    public T orWhereValues(String column, Object... values) {
        return where("OR", column, "=", values);
    }

    /**
     * Adds {@code AND column = ?} for a column of a model's table.
     *
     * @param table the model class
     * @param column the column
     * @param value the value
     * @return this query
     */
    public T where(Class table, String column, Object value) {
        return where(parseColumn(table, column), "=", value);
    }

    /**
     * Adds {@code AND column = ?}; a list or array value becomes {@code IN (...)}.
     *
     * @param column the column
     * @param value the value
     * @return this query
     */
    public T where(String column, Object value) {
        return where(column, "=", value);
    }

    /**
     * Adds a structured or raw predicate joined with AND.
     *
     * @param clause the predicate
     * @return this query
     * @throws IllegalArgumentException when the number of values does not match the operator
     */
    public T where(CreatedClause clause) {
        return where("AND", clause);
    }

    /**
     * Adds a structured or raw predicate joined with OR.
     *
     * @param clause the predicate
     * @return this query
     * @throws IllegalArgumentException when the number of values does not match the operator
     */
    public T orWhere(CreatedClause clause) {
        return where("OR", clause);
    }

    /**
     * Adds a predicate given as a clause, after checking that its values fit the operator.
     *
     * @param prefix {@code AND} or {@code OR}
     * @param clause the predicate
     * @return this query
     * @throws IllegalArgumentException when the number of values does not match the operator
     */
    private T where(String prefix, CreatedClause clause) {
        java.util.Objects.requireNonNull(clause, "clause");
        Object[] parameters = java.util.Objects.requireNonNull(clause.getParameters(), "parameters").clone();
        String operator = clause.isRaw() ? clause.getOperator()
                : database.getDialect().normalizeOperator(clause.getOperator());
        boolean needsValue = clause.isRaw() || !("IS NULL".equals(operator)
                || "IS NOT NULL".equals(operator));
        if (!clause.isRaw() && !needsValue && parameters.length != 0) {
            throw new IllegalArgumentException("NULL predicates do not accept parameters");
        }
        if (!clause.isRaw() && needsValue && parameters.length == 0
                && !"IN".equals(operator) && !"NOT IN".equals(operator)) {
            throw new IllegalArgumentException(operator + " requires parameters");
        }
        Object value = !clause.isRaw() && parameters.length == 1 ? parameters[0] : parameters;
        return where(prefix, clause.getQuery(), operator, value,
                clause.isRaw(), needsValue);
    }

    /**
     * Adds {@code AND column <operator> ?}.
     *
     * <pre>{@code
     * query.where("age", ">=", 18).where("name", "LIKE", "Ana%");
     * }</pre>
     *
     * @param column the column
     * @param operator an operator accepted by the dialect ({@code =}, {@code <>}, {@code LIKE}, {@code IN}...)
     * @param value the value (a list or array for IN/NOT IN, two values for BETWEEN)
     * @return this query
     * @throws IllegalArgumentException for an operator the dialect does not accept
     */
    public T where(String column, String operator, Object value) {
        return where("AND", column, operator, value);
    }

    /**
     * Opens a parenthesized group: the following predicates are grouped until {@link #closeParentheses()}.
     *
     * @return this query
     */
    public T openParentheses() {
        whereLevel++;
        pendingOpens++;
        return (T) this;
    }

    /**
     * Closes the current parenthesized group.
     *
     * @return this query
     */
    public T closeParentheses() {
        if (whereLevel == 0) {
            return (T) this;
        }
        whereLevel--;
        if (pendingOpens > 0) {
            pendingOpens--; // empty group: nothing to render
        } else if (!wheres.isEmpty()) {
            wheres.get(wheres.size() - 1).closes++;
        }
        return (T) this;
    }

    /**
     * Adds a predicate with full control.
     *
     * @param prefix {@code AND} or {@code OR}
     * @param column the column, or the SQL text when {@code raw}
     * @param operator the operator (ignored when {@code raw})
     * @param value the value(s)
     * @param raw {@code true} to insert {@code column} as SQL
     * @param hasValue {@code false} for operators without value such as {@code IS NULL}
     * @return this query
     * @throws IllegalArgumentException for an operator the dialect does not accept
     */
    public T where(String prefix, String column, String operator, Object value, boolean raw, boolean hasValue) {
        String op = normalizeOperator(operator, raw, getDatabase().getDialect());
        Object[] parameters = hasValue ? (raw ? buildRaw(value) : new Object[]{value}) : new Object[0];
        if (!raw && ("IS NULL".equals(op) || "IS NOT NULL".equals(op)) && value == null) {
            parameters = new Object[0];
        }
        CreatedClause clause = raw ? CreatedClause.raw(column, parameters) : new CreatedClause(column, op, parameters);
        String normalizedPrefix = normalizePrefix(firstWhere ? null : prefix);
        wheres.add(new WhereEntry(clause, normalizedPrefix, pendingOpens));
        pendingOpens = 0;
        firstWhere = false;
        return (T) this;
    }

    /**
     * Adds a predicate.
     *
     * @param prefix {@code AND} or {@code OR}
     * @param column the column
     * @param operator the operator
     * @param value the value(s)
     * @return this query
     * @throws IllegalArgumentException for an operator the dialect does not accept
     */
    public T where(String prefix, String column, String operator, Object value) {
        return where(prefix, column, operator, value, false, true);
    }

    /**
     * Returns the values bound to the statement, in placeholder order.
     *
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     * @return the parameters
     */
    public Object[] buildParam(char type) {
        QueryType operation = QueryType.from(type);
        List<Object> parameters = new ArrayList<>();
        if (operation == QueryType.SELECT) {
            appendParameters(parameters, selects, operation, Kind.COLUMN);
        } else if (operation == QueryType.INSERT || operation == QueryType.UPDATE) {
            appendParameters(parameters, sets, operation, Kind.SET);
        }
        if (operation == QueryType.SELECT) {
            appendParameters(parameters, joins, operation, Kind.JOIN);
        }
        for (WhereEntry where : wheres) {
            java.util.Collections.addAll(parameters, render(where.clause, operation, Kind.WHERE).getParameters());
        }
        appendParameters(parameters, groups, operation, Kind.GROUP);
        appendParameters(parameters, orders, operation, Kind.ORDER);
        if (limitValue == null && offsetValue != null) {
            java.util.Collections.addAll(parameters, database.getDialect().limitForOffset(operation).getParameters());
        }
        if (limitValue != null) {
            java.util.Collections.addAll(parameters, database.getDialect().limit(limitValue, operation).getParameters());
        }
        if (offsetValue != null) {
            java.util.Collections.addAll(parameters, database.getDialect().offset(offsetValue, operation).getParameters());
        }
        return parameters.toArray();
    }

    /**
     * Appends the JOIN clauses, in SELECT statements only: INSERT, UPDATE and DELETE are written without them (a
     * model with {@code join = true} columns can still be saved and deleted).
     *
     * @param sql the statement being built
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     */
    protected void buildJoin(StringBuilder sql, char type) {
        if (QueryType.from(type) == QueryType.SELECT) { // INSERT, UPDATE and DELETE have no JOIN clause
            buildQuery(type, sql, " ", joins, " ", " ", Kind.JOIN);
        }
    }

    /**
     * Appends the GROUP BY clause.
     *
     * @param sql the statement being built
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     */
    protected void buildGroupBy(StringBuilder sql, char type) {
        buildQuery(type, sql, " GROUP BY", groups, " ", ", ", Kind.GROUP);
    }

    /**
     * Appends the WHERE clause.
     *
     * @param sql the statement being built
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     */
    protected void buildWhere(StringBuilder sql, char type) {
        if (wheres.isEmpty()) {
            return;
        }
        sql.append(" WHERE ");
        int depth = 0;
        for (WhereEntry where : wheres) {
            if (where.prefix != null) {
                sql.append(" ").append(where.prefix).append(" ");
            }
            for (int i = 0; i < where.opens; i++) {
                sql.append("(");
            }
            sql.append(render(where.clause, QueryType.from(type), Kind.WHERE).getQuery());
            int closes = Math.min(where.closes, depth + where.opens);
            for (int i = 0; i < closes; i++) {
                sql.append(")");
            }
            depth += where.opens - closes;
        }
        for (int i = 0; i < depth; i++) {
            sql.append(")");
        }
    }

    /**
     * Appends the OFFSET clause.
     *
     * @param sql the statement being built
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     */
    protected void buildOffset(StringBuilder sql, char type) {
        if (offsetValue != null) {
            sql.append(" OFFSET ").append(database.getDialect().offset(offsetValue, QueryType.from(type)).getQuery());
        }
    }

    /**
     * Appends the LIMIT clause (or the dialect's implicit limit when only OFFSET is set).
     *
     * @param sql the statement being built
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     */
    protected void buildLimit(StringBuilder sql, char type) {
        QueryType operation = QueryType.from(type);
        if (limitValue != null) {
            sql.append(" LIMIT ").append(database.getDialect().limit(limitValue, operation).getQuery());
        } else if (offsetValue != null) {
            String implicit = database.getDialect().limitForOffset(operation).getQuery();
            if (!implicit.isEmpty()) {
                sql.append(" LIMIT ").append(implicit);
            }
        }
    }

    /**
     * Appends the ORDER BY clause.
     *
     * @param sql the statement being built
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     */
    protected void buildOrderBy(StringBuilder sql, char type) {
        buildQuery(type, sql, " ORDER BY", orders, " ", ", ", Kind.ORDER);
    }

    /**
     * Appends {@code FROM "table"}.
     *
     * @param sql the statement being built
     */
    protected void buildTable(StringBuilder sql) {;
        sql.append(" FROM ");
        sql.append(parseColumn(null, table, database.getDialect()));
    }

    /**
     * Appends {@code SELECT} and the columns ({@code *} when none).
     *
     * @param sql the statement being built
     */
    protected void buildSelect(StringBuilder sql) {
        int t = buildQuery('S', sql, "SELECT", selects, " ", ", ", Kind.COLUMN);
        if (t == 0) {
            sql.append("SELECT *");
        }
    }

    /**
     * Appends {@code SELECT DISTINCT} and the columns.
     *
     * @param sql the statement being built
     */
    protected void buildSelectDistinct(StringBuilder sql) {
        int t = buildQuery('S', sql, "SELECT DISTINCT", selects, " ", ", ", Kind.COLUMN);
        if (t == 0) {
            sql.append("SELECT *");
        }
    }

    /**
     * Appends {@code UPDATE "table" SET ...}.
     *
     * @param sql the statement being built
     */
    protected void buildUpdate(StringBuilder sql) {
        sql.append("UPDATE ");
        sql.append(parseColumn(null, table, database.getDialect()));
        sql.append(" SET");
        buildQuery('U', sql, null, sets, " ", ", ", Kind.SET);

    }

    /**
     * Appends {@code INSERT INTO "table" (...) VALUES (...)}.
     *
     * @param sql the statement being built
     */
    protected void buildInsert(StringBuilder sql) {
        sql.append("INSERT INTO ");
        sql.append(parseColumn(null, table, database.getDialect()));
        List<CreatedClause> assignments = sets;
        sql.append(" (");
        for (int i = 0; i < assignments.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(database.getDialect().column(assignments.get(i).getQuery(), QueryType.INSERT).getQuery());
        }
        sql.append(") VALUES (");
        for (int i = 0; i < assignments.size(); i++) {
            if (i > 0) {
                sql.append(", ");
            }
            sql.append(render(assignments.get(i), QueryType.INSERT, Kind.SET).getQuery());
        }
        sql.append(")");
    }

    /**
     * Appends {@code DELETE}.
     *
     * @param sql the statement being built
     */
    protected void buildDelete(StringBuilder sql) {
        sql.append("DELETE");
    }

    /**
     * Renders the statement.
     *
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     * @return the SQL with {@code ?} placeholders
     */
    public StringBuilder build(char type) {
        StringBuilder sql = new StringBuilder();

        switch (type) {
            case 'U': {
                buildUpdate(sql);
                break;
            }
            case 'D': {
                buildDelete(sql);
                buildTable(sql);
                break;
            }
            case 'I': {
                buildInsert(sql);
                break;
            }
            case 'C': {
                buildSelectDistinct(sql);
                buildTable(sql);
                break;
            }
            default: {
                buildSelect(sql);
                buildTable(sql);
            }
        }

        buildJoin(sql, type);

        buildWhere(sql, type);

        buildGroupBy(sql, type);

        buildOrderBy(sql, type);

        buildLimit(sql, type);

        buildOffset(sql, type);

        return sql;
    }

    /**
     * Renders the statement.
     *
     * @param type {@code 'S'} SELECT, {@code 'C'} SELECT DISTINCT, {@code 'I'} INSERT, {@code 'U'} UPDATE or {@code 'D'} DELETE
     * @return the SQL with {@code ?} placeholders
     */
    public String toString(char type) {
        return build(type).toString();
    }

    /**
     * Renders the SELECT statement.
     *
     * @return the SQL with {@code ?} placeholders
     */
    @Override
    public String toString() {
        return toString('S');
    }

    /** Removes every clause, LIMIT and OFFSET (the table is kept). */
    public void reset() {
        selects.clear();
        sets.clear();
        joins.clear();
        groups.clear();
        orders.clear();
        wheres.clear();
        limitValue = null;
        offsetValue = null;
        firstWhere = true;
        whereLevel = 0;
        pendingOpens = 0;
    }

    /**
     * Quotes a column reference, qualifying it with the table unless it already contains a dot.
     *
     * @param table the table, or {@code null}
     * @param col the column ({@code *} allowed)
     * @param type the dialect
     * @return the quoted reference, for example {@code "users"."name"}
     */
    public static String parseColumn(String table, String col, Dialect type) {
        if (col == null) {
            return null;
        }
        if ("*".equals(col)) {
            if (table == null || table.isEmpty()) {
                return "*";
            }
            return normalizeIdentifierPath(table, type) + ".*";
        }
        if (col.contains(".")) {
            return normalizeIdentifierPath(col, type);
        }
        String quotedColumn = quoteIdentifier(col, type);
        if (table == null || table.isEmpty()) {
            return quotedColumn;
        }
        return normalizeIdentifierPath(table, type) + "." + quotedColumn;
    }

    /**
     * Checks a WHERE prefix.
     *
     * @param prefix {@code AND} or {@code OR} in any case, or {@code null}
     * @return the prefix in upper case, or {@code null}
     * @throws IllegalArgumentException for anything else
     */
    private static String normalizePrefix(String prefix) {
        if (prefix == null) {
            return null;
        }
        String value = prefix.trim().toUpperCase(Locale.ROOT);
        if (!"AND".equals(value) && !"OR".equals(value)) {
            throw new IllegalArgumentException("Unsupported WHERE prefix: " + prefix);
        }
        return value;
    }

    /**
     * Checks a JOIN type: {@code INNER}, {@code LEFT} or {@code RIGHT}, with or without {@code JOIN} and {@code OUTER}; {@code JOIN} alone is {@code INNER}.
     *
     * @param join the type as written
     * @return {@code INNER JOIN}, {@code LEFT JOIN} or {@code RIGHT JOIN}
     * @throws IllegalArgumentException for any other type
     */
    private static String normalizeJoin(String join) {
        if (join == null) {
            throw new IllegalArgumentException("JOIN type cannot be null");
        }
        // INNER, LEFT or RIGHT, with or without JOIN; LEFT/RIGHT OUTER are the same joins; JOIN alone is INNER
        String value = join.trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (value.equals("JOIN")) {
            value = "INNER";
        } else if (value.endsWith(" JOIN")) {
            value = value.substring(0, value.length() - " JOIN".length());
        }
        if (value.endsWith(" OUTER") && !value.startsWith("INNER")) {
            value = value.substring(0, value.length() - " OUTER".length());
        }
        if (!"INNER".equals(value) && !"LEFT".equals(value) && !"RIGHT".equals(value)) {
            throw new IllegalArgumentException("Unsupported JOIN type: " + join);
        }
        return value + " JOIN";
    }

    /**
     * Checks an ORDER BY direction.
     *
     * @param order {@code ASC} or {@code DESC} in any case, or {@code null} for {@code ASC}
     * @return the direction in upper case
     * @throws IllegalArgumentException for anything else
     */
    private static String normalizeOrder(String order) {
        String value = order == null ? "ASC" : order.trim().toUpperCase(Locale.ROOT);
        if (!"ASC".equals(value) && !"DESC".equals(value)) {
            throw new IllegalArgumentException("Unsupported ORDER BY direction: " + order);
        }
        return value;
    }

    /**
     * Checks a comparison operator with the dialect, unless the predicate is raw SQL.
     *
     * @param operator the operator
     * @param raw whether the predicate is raw SQL
     * @param dialect the dialect
     * @return the operator as the dialect writes it
     */
    private static String normalizeOperator(String operator, boolean raw, Dialect dialect) {
        if (raw) {
            return operator;
        }
        return dialect.normalizeOperator(operator);
    }

    /**
     * Quotes one plain identifier; quotes already around it are removed first.
     *
     * @param identifier the identifier
     * @param type the dialect
     * @return the quoted identifier
     * @throws IllegalArgumentException when it is empty or not a plain identifier
     */
    private static String quoteIdentifier(String identifier, Dialect type) {
        identifier = normalizeIdentifier(identifier);
        if (identifier == null || identifier.isEmpty()) {
            throw new IllegalArgumentException("Identifier cannot be empty");
        }
        if (!IDENTIFIER.matcher(identifier).matches()) {
            throw new IllegalArgumentException("Unsafe SQL identifier: " + identifier);
        }
        return type.carrot() + identifier + type.carrot();
    }

    /**
     * Trims an identifier and removes the double quotes or backticks around it.
     *
     * @param identifier the identifier, or {@code null}
     * @return the bare identifier, or {@code null}
     */
    private static String normalizeIdentifier(String identifier) {
        if (identifier == null) {
            return null;
        }
        String value = identifier.trim();
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            boolean quotedByDouble = first == '"' && last == '"';
            boolean quotedByBacktick = first == '`' && last == '`';
            if (quotedByDouble || quotedByBacktick) {
                value = value.substring(1, value.length() - 1).trim();
            }
        }
        return value;
    }

    /**
     * Builds the clause of one {@link #select(String...)} entry: a plain column is quoted by the dialect, while
     * {@code expression AS alias} and function calls are checked and re-rendered by {@link SafeExpression}.
     *
     * @param column the select entry
     * @param dialect the dialect
     * @return the clause
     */
    private static CreatedClause selectClause(String column, Dialect dialect) {
        String value = column.trim();
        String[] parts = SELECT_AS.split(value, 2);
        if (parts.length == 2) {
            String expression = parts[0].trim();
            String rendered = isSimpleIdentifierExpression(expression) && !expression.contains("*")
                    ? normalizeIdentifierPath(expression, dialect) : SafeExpression.render(expression, dialect);
            return CreatedClause.raw(rendered + " AS " + quoteIdentifier(parts[1], dialect));
        }
        if (isSqlFunctionExpression(value)) {
            return CreatedClause.raw(SafeExpression.render(value, dialect));
        }
        return new CreatedClause(value, "=", new Object[0]);
    }

    /**
     * Refuses an empty text.
     *
     * @param value the text
     * @param name what the text is, for the message
     * @return the text
     * @throws IllegalArgumentException when it is {@code null} or blank
     */
    private static String requireText(String value, String name) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(name + " cannot be empty");
        }
        return value;
    }

    /**
     * Whether an expression is {@code *} or a dotted path of plain identifiers, such as {@code users.name} or {@code users.*}.
     *
     * @param expression the expression, or {@code null}
     * @return {@code true} for such a path
     */
    static boolean isSimpleIdentifierExpression(String expression) {
        if (expression == null) {
            return false;
        }
        String value = normalizeIdentifier(expression);
        if (value == null || value.isEmpty()) {
            return false;
        }
        if ("*".equals(value)) {
            return true;
        }
        String[] parts = value.split("\\.");
        for (String part : parts) {
            if (!"*".equals(part) && !IDENTIFIER.matcher(part).matches()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether an expression looks like a function call, such as {@code count(*)}.
     *
     * @param expression the expression, or {@code null}
     * @return {@code true} for a call
     */
    static boolean isSqlFunctionExpression(String expression) {
        if (expression == null) {
            return false;
        }
        String value = expression.trim();
        return !value.isEmpty() && SQL_FUNCTION.matcher(value).matches();
    }

    /**
     * Quotes each part of a dotted path, such as {@code users.name}.
     *
     * @param identifier the path, or {@code null}
     * @param type the dialect
     * @return the quoted path, or {@code null}
     * @throws IllegalArgumentException when a part is empty or not a plain identifier
     */
    private static String normalizeIdentifierPath(String identifier, Dialect type) {
        if (identifier == null) {
            return null;
        }
        String value = identifier.trim();
        if (value.isEmpty()) {
            throw new IllegalArgumentException("Identifier cannot be empty");
        }
        String[] parts = value.split("\\.");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append(".");
            }
            sb.append(quoteIdentifier(parts[i], type));
        }
        return sb.toString();
    }

    /**
     * Quotes a column reference with this query's dialect.
     *
     * @param table the table, or {@code null}
     * @param col the column
     * @return the quoted reference
     */
    public String parseColumn(String table, String col) {
        return parseColumn(table, col, getDatabase().getDialect());
    }

    /**
     * Quotes a column of a model's table with this query's dialect.
     *
     * @param table the model class
     * @param col the column
     * @return the quoted reference
     */
    public String parseColumn(Class<? extends Model> table, String col) {
        return parseColumn(ModelUtil.getTable(table), col, getDatabase().getDialect());
    }

    /**
     * Renders {@code "table"."column" AS "alias"} for a model's table.
     *
     * @param table the model class
     * @param col the column
     * @param alias the alias
     * @return the SQL
     */
    public String parseColumnAs(Class<? extends Model> table, String col, String alias) {
        return parseColumn(ModelUtil.getTable(table), col, getDatabase().getDialect()) + " AS "
                + quoteIdentifier(alias, getDatabase().getDialect());
    }

    /**
     * Renders {@code "table"."column" AS "alias"}.
     *
     * @param table the table
     * @param col the column
     * @param alias the alias
     * @return the SQL
     */
    public String parseColumnAs(String table, String col, String alias) {
        return parseColumn(table, col, getDatabase().getDialect()) + " AS "
                + quoteIdentifier(alias, getDatabase().getDialect());
    }

    /**
     * Copies a clause with its own array of values, so later changes to the caller's array do not reach the query.
     *
     * @param clause the clause
     * @return the copy
     */
    private static CreatedClause copy(CreatedClause clause) {
        java.util.Objects.requireNonNull(clause, "clause");
        Object[] values = clause.getParameters().clone();
        CreatedClause result = new CreatedClause(clause.getQuery(), clause.getOperator(), values);
        result.setRaw(clause.isRaw());
        return result;
    }

    /**
     * Renders one clause with the dialect; a column without a table gets the main table.
     *
     * @param source the clause
     * @param type the kind of statement
     * @param kind the part of the statement
     * @return the SQL and its values
     */
    private RenderedClause render(CreatedClause source, QueryType type, Kind kind) {
        CreatedClause clause = source;
        if (!source.isRaw() && kind != Kind.SET && kind != Kind.JOIN) {
            String name = source.getQuery();
            if (!name.contains(".") && table != null && !table.isEmpty()) {
                name = table + "." + name;
            }
            clause = new CreatedClause(name, source.getOperator(), source.getParameters());
        }
        Dialect dialect = database.getDialect();
        switch (kind) {
            case COLUMN: return dialect.column(clause, type);
            case SET: return dialect.set(clause, type);
            case JOIN: return dialect.join(clause, type);
            case GROUP: return dialect.groupBy(clause, type);
            case ORDER: return dialect.orderBy(clause, type);
            case WHERE: return dialect.where(clause, type);
            default: throw new IllegalArgumentException("Unsupported clause kind: " + kind);
        }
    }

    /**
     * Adds the values of the rendered clauses, in order.
     *
     * @param parameters receives the values
     * @param clauses the clauses
     * @param type the kind of statement
     * @param kind the part of the statement
     */
    private void appendParameters(List<Object> parameters, List<CreatedClause> clauses, QueryType type, Kind kind) {
        for (CreatedClause clause : clauses) {
            java.util.Collections.addAll(parameters, render(clause, type, kind).getParameters());
        }
    }

    /**
     * Appends a part of the statement: the keyword, then the rendered clauses with their separators.
     *
     * @param type the kind of statement, as a letter of {@link QueryType}
     * @param sql receives the SQL
     * @param keyword the keyword, such as {@code " WHERE "}, or {@code null}
     * @param clauses the clauses
     * @param firstSeparator text before the first clause
     * @param separator text between clauses
     * @param kind the part of the statement
     * @return how many clauses were appended
     */
    private int buildQuery(char type, StringBuilder sql, String keyword, List<CreatedClause> clauses,
            String firstSeparator, String separator, Kind kind) {
        if (clauses.isEmpty()) {
            return 0;
        }
        if (keyword != null) {
            sql.append(keyword);
        }
        for (int i = 0; i < clauses.size(); i++) {
            sql.append(i == 0 ? firstSeparator : separator);
            sql.append(render(clauses.get(i), QueryType.from(type), kind).getQuery());
        }
        return clauses.size();
    }

    /**
     * Returns the database that renders and runs the query.
     *
     * @return the database
     */
    public Database getDatabase() {
        return database;
    }

    /**
     * Sets the database that renders and runs the query.
     *
     * @param database the database
     */
    public void setDatabase(Database database) {
        this.database = database;
    }

    /**
     * Returns the table.
     *
     * @return the table name, or {@code null}
     */
    public String getTable() {
        return table;
    }

    /**
     * Sets the table.
     *
     * @param table the table name
     */
    public void setTable(String table) {
        this.table = table;
    }

    /**
     * Removes the selected columns.
     *
     * @return the removed select clauses
     */
    public List<CreatedClause> clearSelects() {
        List<CreatedClause> removed = new ArrayList<>(selects);
        selects.clear();
        return removed;
    }

    /** Removes the INSERT/UPDATE values. */
    public void clearSets() {
        sets.clear();
    }

    /** Removes every WHERE predicate and open group. */
    public void clearWhere() {
        firstWhere = true;
        whereLevel = 0;
        pendingOpens = 0;
        wheres.clear();
    }

    /**
     * Executes the INSERT and passes the generated keys to the callback.
     *
     * @param callback receives the generated keys (may be {@code null} when no row was inserted)
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public void tryExecuteInsert(DatabaseResultset callback) throws SQLException, Exception {
        database.tryExecuteReturnigGeneratedKeys(callback, build('I').toString(), buildParam('I'));
    }

    /**
     * Executes the UPDATE.
     *
     * @return the number of updated rows
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public long tryExecuteUpdate() throws SQLException, Exception {
        return database.tryExecuteUpdate(build('U').toString(), buildParam('U'));
    }

    /**
     * Executes the SELECT and passes the result set to the callback.
     *
     * @param callback reads the rows
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public void tryExecuteSelect(DatabaseResultset callback) throws SQLException, Exception {
        database.tryExecute(callback, build('S').toString(), buildParam('S'));
    }

    /**
     * Executes the SELECT DISTINCT and passes the result set to the callback.
     *
     * @param callback reads the rows
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public void tryExecuteSelectDistinct(DatabaseResultset callback) throws SQLException, Exception {
        database.tryExecute(callback, build('C').toString(), buildParam('S'));
    }

    /**
     * Executes the DELETE.
     *
     * @return the number of deleted rows
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public long tryExecuteDelete() throws SQLException, Exception {
        return database.tryExecuteUpdate(build('D').toString(), buildParam('D'));
    }

    /**
     * Executes the DELETE without throwing.
     *
     * @return the number of deleted rows, or {@code -1} on error
     */
    public long delete() {
        try {
            return tryExecuteDelete();
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return -1;
        }
    }

    /**
     * Executes the UPDATE without throwing.
     *
     * @return the number of updated rows, or {@code -1} on error
     */
    public long update() {
        try {
            return tryExecuteUpdate();
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return -1;
        }
    }

    /**
     * Counts the distinct non-null values of a column with the current filters.
     *
     * @param column the column
     * @return the count
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public long tryCountDistinct(String column) throws SQLException, Exception {
        long[] value = new long[1];
        List<CreatedClause> rem = clearSelects();
        selectRaw("count(DISTINCT " + parseColumn(null, column, getDatabase().getDialect()) + ")");
        tryExecuteSelect((res) -> {
            if (res.next()) {
                value[0] = res.getLong(1);
            }
        });
        clearSelects();
        selects.addAll(rem);
        return value[0];
    }

    /**
     * Counts the rows matching the current filters (selected columns are restored afterwards).
     *
     * @return the count
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public long tryCount() throws SQLException, Exception {
        long[] value = new long[1];
        List<CreatedClause> rem = clearSelects();
        selectRaw("count(*)");
        tryExecuteSelect((res) -> {
            if (res.next()) {
                value[0] = res.getLong(1);
            }
        });
        clearSelects();
        selects.addAll(rem);
        return value[0];
    }

    /**
     * Counts distinct non-null values without throwing.
     *
     * @param column the column
     * @return the count, or {@code -1} on error
     */
    public long countDistinct(String column) {
        try {
            return tryCountDistinct(column);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return -1;
    }

    /**
     * Counts the rows matching the current filters without throwing.
     *
     * @return the count, or {@code -1} on error
     */
    public long count() {
        try {
            return tryCount();
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return -1;
    }

    /**
     * Runs the SELECT DISTINCT and returns the rows as JSON objects.
     *
     * @return the rows, or {@code null} on error
     */
    public JsonArray getDistinctAsJsonArray() {
        return database.executeAsJson(build('C').toString(), buildParam('S'));
    }

    /**
     * Runs the SELECT DISTINCT and returns {@code {"head": [...], "body": [...]}}.
     *
     * @return the result, or {@code null} on error
     */
    public JsonObject getDistinctAsJsonObject() {
        return database.executeAsJsonObject(build('C').toString(), buildParam('S'));
    }

    /**
     * Runs the SELECT and returns the rows as JSON objects.
     *
     * @return the rows, or {@code null} on error
     */
    public JsonArray getAsJsonArray() {
        return database.executeAsJson(build('S').toString(), buildParam('S'));
    }

    /**
     * Runs the SELECT and returns {@code {"head": [...], "body": [...]}}.
     *
     * @return the result, or {@code null} on error
     */
    public JsonObject getAsJsonObject() {
        return database.executeAsJsonObject(build('S').toString(), buildParam('S'));
    }

    /**
     * Runs the SELECT and exports the rows as one INSERT statement with escaped literals.
     *
     * @return the statement, or {@code null} when there are no rows or the query failed
     */
    public String getAsInsertSql() {
        try {
            return tryGetAsInsertSql();
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return null;
        }
    }

    /**
     * Runs the SELECT and exports the rows as one INSERT statement. Values are written from their JDBC types:
     * strings and dates through {@link Dialect#stringLiteral(String)}, binary data through
     * {@link Dialect#binaryLiteral(byte[])}.
     *
     * @return the statement, or {@code null} when there are no rows
     * @throws SQLException if the query fails
     * @throws Exception on any other failure
     */
    public String tryGetAsInsertSql() throws SQLException, Exception {
        Dialect dialect = database.getDialect();
        StringBuilder sb = new StringBuilder();
        int[] rows = {0};
        tryExecuteSelect(rs -> {
            java.sql.ResultSetMetaData meta = rs.getMetaData();
            int count = meta.getColumnCount();
            sb.append("INSERT INTO ").append(Dialect.quoteName(dialect, getTable())).append("(");
            for (int i = 1; i <= count; i++) {
                if (i > 1) {
                    sb.append(" ,");
                }
                sb.append(Dialect.quoteName(dialect, meta.getColumnLabel(i)));
            }
            sb.append(")").append(" VALUES\n");
            while (rs.next()) {
                if (rows[0]++ > 0) {
                    sb.append(",\n");
                }
                sb.append("(");
                for (int i = 1; i <= count; i++) {
                    if (i > 1) {
                        sb.append(" ,");
                    }
                    Object value = rs.getObject(i);
                    // dates and times: the driver's own text keeps the time of a TIME column, the microseconds of a
                    // timestamp and the offset of a timestamp with time zone, which java.util.Date would lose
                    String text = value instanceof java.util.Date ? rs.getString(i) : null;
                    sb.append(text != null ? dialect.stringLiteral(text) : literal(dialect, value));
                }
                sb.append(")");
            }
            sb.append(";");
        });
        return rows[0] == 0 ? null : sb.toString();
    }

    /**
     * Writes a JDBC value as an SQL literal for {@link #tryGetAsInsertSql()}.
     *
     * @param dialect the dialect
     * @param value the value, or {@code null}
     * @return the literal
     * @throws SQLException if binary data cannot be read
     */
    private static String literal(Dialect dialect, Object value) throws SQLException {
        if (value == null) {
            return "null";
        }
        if ((value instanceof Double || value instanceof Float) && !Double.isFinite(((Number) value).doubleValue())) {
            return dialect.nonFiniteLiteral(((Number) value).doubleValue());
        }
        if (value instanceof Boolean || value instanceof Number) {
            return value.toString();
        }
        if (value instanceof byte[]) {
            return dialect.binaryLiteral((byte[]) value);
        }
        if (value instanceof java.sql.Blob) {
            java.sql.Blob blob = (java.sql.Blob) value;
            return dialect.binaryLiteral(blob.getBytes(1, (int) blob.length()));
        }
        if (value instanceof java.util.Date) {
            return dialect.stringLiteral(github.alexozk.database.model.cast.CastUtil.toJson((java.util.Date) value)
                    .getAsString());
        }
        return dialect.stringLiteral(value.toString());
    }
}
