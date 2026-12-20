package github.alexozk.database.query;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import github.alexozk.database.LogDatabase;
import github.alexozk.database.dialect.Dialect;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelUtil;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Applies a JSON query to a {@link QueryModel}: the implementation of {@link QueryModel#query(JsonObject)}.
 *
 * <p>The JSON comes from clients, so it can only name selectable columns of the model and the tables the query
 * allows to join; values are always bound as parameters. Anything that cannot be applied (an unknown key or column,
 * an operator the dialect does not accept, a value of the wrong kind, a join that is not allowed) is left out and
 * reported with {@link LogDatabase#warn(String)}; the rest of the query still applies.</p>
 *
 * <pre>
 * {
 *   "select":   ["id", "name"],
 *   "where":    {"active": true, "age": {"&gt;=": 18}, "city": ["Recife", "Natal"],
 *                "or": [{"email": {"null": true}}, {"name": {"like": "A%"}}]},
 *   "orderBy":  ["-age", "name"],
 *   "groupBy":  ["city"],
 *   "page": 2, "pageSize": 20,
 *   "join":     {"table": "teams", "type": "left", "on": {"team_id": "id"}}
 * }
 * </pre>
 *
 * @param <M> the model type
 */
final class JsonQuery<M extends Model<M>> {

    /** Top-level keys, normalized (lower case, without {@code _} and {@code -}). */
    private static final List<String> KEYS = Arrays.asList("select", "where", "orderby", "groupby", "limit", "offset",
            "page", "pagesize", "join");

    /** Most levels of {@code and}/{@code or} groups in one {@code where}; deeper groups are ignored. */
    static final int MAX_DEPTH = 32;

    /**
     * Most conditions one JSON query adds; the rest are ignored. It keeps the SQL within what every database parses
     * (SQLite refuses expressions more than 1000 levels deep) and the number of bound values reasonable.
     */
    static final int MAX_CONDITIONS = 500;

    /** Most values in one list ({@code in}, {@code not in}, an array of values); a longer list is ignored. */
    static final int MAX_VALUES = 1000;

    /** Longest pattern of {@code like}-style operators; SQLite refuses patterns longer than 50 000 characters. */
    static final int MAX_PATTERN = 10_000;

    /** Operators that match a text pattern: only for columns stored as text, with the pattern length limited. */
    private static final List<String> PATTERN = Arrays.asList("LIKE", "NOT LIKE", "ILIKE", "NOT ILIKE", "GLOB");

    /**
     * Operators kept out of JSON queries: regular expressions abort the query when the pattern is malformed, and
     * {@code MATCH}/{@code REGEXP} need extensions plain SQLite does not have. The Query API still accepts them.
     */
    private static final List<String> NOT_IN_JSON = Arrays.asList("~", "~*", "!~", "!~*", "SIMILAR TO",
            "NOT SIMILAR TO", "REGEXP", "RLIKE", "MATCH");

    /** Operators that take no value: {@code "null": true|false} is written instead. */
    private static final List<String> NO_VALUE = Arrays.asList("IS", "IS NULL", "IS NOT NULL", "EXISTS", "NOT EXISTS");

    /** A plain SQL identifier, for the columns of joined tables. */
    private static final java.util.regex.Pattern IDENTIFIER = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /** The query that receives the clauses. */
    private final QueryModel<M> query;
    /** Model whose columns may be used. */
    private final Class<? extends Model<M>> model;
    /** Tables allowed in {@code "join"} besides those referenced by foreign keys. */
    private final List<String> allowedJoins;
    /** Tables joined so far, by earlier JSON of the same query or by this one. */
    private final List<String> joined = new ArrayList<>();
    /** Dialect of the database, for the operators it accepts. */
    private final Dialect dialect;

    /** Current level of {@code and}/{@code or} groups, checked against {@link #MAX_DEPTH}. */
    private int depth;

    /** Conditions added so far, checked against {@link #MAX_CONDITIONS}. */
    private int conditions;

    /** Columns of {@code groupBy}: when there are any, {@code select} and {@code orderBy} keep to them. */
    private List<String> grouped = new ArrayList<>();

    /**
     * Creates a parser for one JSON of a query.
     *
     * @param query the query that receives the clauses
     * @param model the model whose columns may be used
     * @param allowedJoins tables allowed in {@code "join"} besides those referenced by foreign keys
     * @param joinedBefore tables joined by earlier JSON of the same query
     * @param joinModels models allowed by {@code allowJsonJoins(Class...)}, by lower-case table name
     */
    JsonQuery(QueryModel<M> query, Class<? extends Model<M>> model, List<String> allowedJoins, List<String> joinedBefore,
            Map<String, Class<?>> joinModels) {
        this.query = query;
        this.model = model;
        this.allowedJoins = allowedJoins;
        this.joined.addAll(joinedBefore);
        this.joinModels = joinModels;
        this.dialect = query.getDatabase().getDialect();
    }

    /** Models allowed by {@code allowJsonJoins(Class...)}, by lower-case table name. */
    private final Map<String, Class<?>> joinModels;

    /**
     * The model of a joined table, when it is known: allowed with {@code allowJsonJoins(Class...)} or referenced by a
     * {@code foreignKey} of the model. {@code null} for a table allowed only by name.
     *
     * @param table the joined table
     * @return the model class, or {@code null}
     */
    private Class<?> joinedModel(String table) {
        Class<?> known = joinModels.get(table.toLowerCase(Locale.ROOT));
        if (known != null) {
            return known;
        }
        for (Field field : ModelUtil.getAllColumns(model)) {
            Column column = field.getAnnotation(Column.class);
            if (ModelUtil.isForeign(column) && table.equalsIgnoreCase(ModelUtil.getTable(column.foreignKey()))) {
                return column.foreignKey();
            }
        }
        return null;
    }

    /**
     * The database name of a selectable column of {@code joinedModel} called {@code name} (column or field name), or
     * {@code null}: a column the joined model hides cannot be used in a join condition.
     *
     * @param joinedModel the joined model
     * @param name the column as the JSON names it
     * @return the column name, or {@code null}
     */
    private static String selectableColumn(Class<?> joinedModel, String name) {
        for (Field field : ModelUtil.getAllColumns(joinedModel)) {
            Column column = field.getAnnotation(Column.class);
            if (column.select() && (name.equals(column.value()) || (!column.name().isEmpty() && name.equals(column.name())))) {
                return column.value();
            }
        }
        return null;
    }

    /**
     * Tables joined by this JSON, so that later JSON joins of the same query may reference them.
     *
     * @return the joined table names, in order
     */
    List<String> joined() {
        return joined;
    }

    /**
     * Prints a warning about a part of the JSON that is ignored.
     *
     * @param message what was wrong
     */
    private void warn(String message) {
        LogDatabase.warn("JSON query on " + query.getTable() + ": " + message + " (ignored)");
    }

    /**
     * Normalizes a top-level key: lower case, without {@code _} and {@code -}.
     *
     * @param name the key as written, or {@code null}
     * @return the normalized key
     */
    private static String key(String name) {
        return name == null ? "" : name.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT);
    }

    /**
     * Applies every part of the query.
     *
     * @param json the query; {@code null} adds nothing
     */
    void apply(JsonObject json) {
        if (json == null) {
            return;
        }
        JsonElement page = null;
        JsonElement pageSize = null;
        JsonElement limit = null;
        JsonElement offset = null;
        JsonElement selectValue = null;
        JsonElement groupValue = null;
        for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
            String name = key(entry.getKey());
            JsonElement value = entry.getValue();
            if (!KEYS.contains(name)) {
                warn("unknown key \"" + entry.getKey() + "\"; the keys are select, where, orderBy, groupBy, limit, offset,"
                        + " page, pageSize and join");
                continue;
            }
            switch (name) {
                case "page":
                    page = value;
                    break;
                case "pagesize":
                    pageSize = value;
                    break;
                case "limit":
                    limit = value;
                    break;
                case "offset":
                    offset = value;
                    break;
                case "select":
                    selectValue = value;
                    break;
                case "groupby":
                    groupValue = value;
                    break;
                default:
                    break;
            }
        }
        // joins first: a later version could let conditions use joined tables
        for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
            if ("join".equals(key(entry.getKey()))) {
                join(entry.getValue());
            }
        }
        if (groupValue != null) {
            grouping(groupValue, selectValue);
        } else if (selectValue != null) {
            select(selectValue);
        }
        for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
            switch (key(entry.getKey())) {
                case "where":
                    where(entry.getValue());
                    break;
                case "orderby":
                    orderBy(entry.getValue());
                    break;
                default:
                    break;
            }
        }
        paging(limit, offset, page, pageSize);
    }

    // ------------------------------------------------------------------ columns

    /**
     * The selectable model field named {@code name} (column or field name), or {@code null}.
     *
     * @param name a column name or a field name
     * @return the field
     */
    private Field field(String name) {
        if (name == null) {
            return null;
        }
        for (Field field : ModelUtil.getAllColumns(model)) {
            Column column = field.getAnnotation(Column.class);
            if (column.select() && (name.equals(column.value()) || (!column.name().isEmpty() && name.equals(column.name())))) {
                return field;
            }
        }
        return null;
    }

    /**
     * Database name of a selectable model column, or {@code null} after a warning.
     *
     * @param name a column name or a field name
     * @param where the part of the query, for the warning
     * @return the column name
     */
    private String column(String name, String where) {
        Field field = field(name);
        if (field == null) {
            warn("unknown column \"" + name + "\" in " + where);
            return null;
        }
        return field.getAnnotation(Column.class).value();
    }

    /**
     * Column names given as a string or an array of strings.
     *
     * @param element a string, an array of strings, or {@code null}
     * @param where the part of the query, for warnings
     * @return the known columns, without repeats; unknown ones are left out
     */
    private List<String> columnList(JsonElement element, String where) {
        List<String> columns = new ArrayList<>();
        List<JsonElement> items = new ArrayList<>();
        if (element != null && element.isJsonArray()) {
            element.getAsJsonArray().forEach(items::add);
        } else if (element != null) {
            items.add(element);
        }
        for (JsonElement item : items) {
            if (item == null || !item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                warn(where + " expects column names, not " + item);
                continue;
            }
            String column = column(item.getAsString(), where);
            if (column != null && !columns.contains(column)) {
                columns.add(column);
            }
        }
        return columns;
    }

    /**
     * Applies {@code "select"}: the columns to return; unknown columns are left out with a warning.
     *
     * @param element a column name or an array of column names
     */
    void select(JsonElement element) {
        List<String> columns = columnList(element, "select");
        if (columns.isEmpty()) {
            return; // the default columns stay
        }
        query.clearSelects();
        for (String column : columns) {
            query.select(column);
        }
    }

    /**
     * Applies {@code "groupBy"} with {@code "select"}: every database except SQLite refuses to return columns that are
     * neither grouped nor aggregated, so only grouped columns are selected (all of them when {@code select} names none
     * of them) and {@code orderBy} keeps to them too; the other columns are left out with a warning.
     *
     * @param groupValue the {@code groupBy} value
     * @param selectValue the {@code select} value, or {@code null}
     */
    private void grouping(JsonElement groupValue, JsonElement selectValue) {
        grouped = columnList(groupValue, "groupBy");
        if (grouped.isEmpty()) {
            if (selectValue != null) {
                select(selectValue);
            }
            return;
        }
        List<String> kept = new ArrayList<>();
        for (String column : selectValue == null ? new ArrayList<String>() : columnList(selectValue, "select")) {
            if (grouped.contains(column)) {
                kept.add(column);
            } else {
                warn("select of \"" + column + "\" needs it in groupBy");
            }
        }
        if (kept.isEmpty()) {
            kept.addAll(grouped);
        }
        query.clearSelects();
        for (String column : kept) {
            query.select(column);
        }
        for (String column : grouped) {
            query.groupBy(column);
        }
    }

    /**
     * Applies {@code "groupBy"}.
     *
     * @param element a column name or an array of column names
     */
    void groupBy(JsonElement element) {
        for (String column : columnList(element, "groupBy")) {
            query.groupBy(column);
        }
    }

    /**
     * Applies {@code "orderBy"}: {@code "name"} or {@code "-name"} (descending), an array of those, or an object such as {@code {"name": "asc", "age": "desc"}}.
     *
     * @param element the order, or {@code null}
     */
    void orderBy(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonArray()) {
            for (JsonElement item : element.getAsJsonArray()) {
                orderBy(item);
            }
        } else if (element.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                JsonElement direction = entry.getValue();
                String dir = direction != null && direction.isJsonPrimitive() ? direction.getAsString().trim().toUpperCase(Locale.ROOT) : "";
                if (!dir.equals("ASC") && !dir.equals("DESC")) {
                    warn("orderBy direction of \"" + entry.getKey() + "\" must be \"asc\" or \"desc\", not " + direction);
                    continue;
                }
                String column = orderColumn(entry.getKey());
                if (column != null) {
                    query.orderBy(column, dir);
                }
            }
        } else if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String text = element.getAsString().trim();
            boolean desc = text.startsWith("-");
            String column = orderColumn(desc || text.startsWith("+") ? text.substring(1) : text);
            if (column != null) {
                query.orderBy(column, desc ? "DESC" : "ASC");
            }
        } else {
            warn("orderBy expects a column name, \"-column\" or {\"column\": \"asc|desc\"}, not " + element);
        }
    }

    /**
     * The column of an {@code orderBy} entry; with {@code groupBy}, only a grouped column.
     *
     * @param name a column name or a field name
     * @return the column name, or {@code null} after a warning
     */
    private String orderColumn(String name) {
        String column = column(name, "orderBy");
        if (column != null && !grouped.isEmpty() && !grouped.contains(column)) {
            warn("orderBy of \"" + name + "\" needs it in groupBy");
            return null;
        }
        return column;
    }

    // ------------------------------------------------------------------ paging

    /**
     * A whole number of at least {@code min}, given as a JSON number or digits, or {@code null} after a warning.
     *
     * @param element the value, or {@code null}
     * @param name the key, for the warning
     * @param min the smallest value accepted
     * @return the number, or {@code null} when absent or invalid
     */
    private Long whole(JsonElement element, String name, long min) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        try {
            if (element.isJsonPrimitive()) {
                long value = new java.math.BigDecimal(element.getAsString().trim()).longValueExact();
                if (value >= min) {
                    return value;
                }
            }
        } catch (ArithmeticException | NumberFormatException ignored) {
            // reported below
        }
        warn(name + " must be a whole number of at least " + min + ", not " + element);
        return null;
    }

    /**
     * Applies {@code "limit"}/{@code "offset"}, or {@code "page"}/{@code "pageSize"} (pages start at 1), which win when both are given.
     *
     * @param limit the most rows, or {@code null}
     * @param offset rows to skip, or {@code null}
     * @param page the page number, or {@code null}
     * @param pageSize rows per page, or {@code null}
     */
    void paging(JsonElement limit, JsonElement offset, JsonElement page, JsonElement pageSize) {
        paging(limit, offset, page, pageSize, 0);
    }

    /**
     * Applies the paging as {@link #paging(JsonElement, JsonElement, JsonElement, JsonElement)} does, with
     * {@code pageSize} and {@code limit} capped at {@code max} first, so page 2 starts right after page 1 even when
     * the client asked for more rows than allowed. A page whose offset does not fit a {@code long} is ignored.
     *
     * @param limit the most rows, or {@code null}
     * @param offset rows to skip, or {@code null}
     * @param page the page number, or {@code null}
     * @param pageSize rows per page, or {@code null}
     * @param max the most rows allowed, or {@code 0} for no cap
     */
    void paging(JsonElement limit, JsonElement offset, JsonElement page, JsonElement pageSize, long max) {
        if (page != null || pageSize != null) {
            Long number = whole(page, "page", 1);
            Long size = whole(pageSize, "pageSize", 1);
            if (number == null || size == null) {
                if (page == null || pageSize == null) {
                    warn("page and pageSize go together");
                }
            } else {
                if (limit != null || offset != null) {
                    warn("limit and offset are replaced by page and pageSize");
                }
                long rows = max > 0 ? Math.min(size, max) : size;
                long skip;
                try {
                    skip = Math.multiplyExact(number - 1, rows);
                } catch (ArithmeticException tooFar) {
                    warn("page " + number + " of " + rows + " rows starts beyond any table");
                    return;
                }
                query.limit(rows);
                query.offset(skip);
                return;
            }
        }
        Long most = whole(limit, "limit", 0);
        Long skip = whole(offset, "offset", 0);
        if (most != null) {
            query.limit(max > 0 ? Math.min(most, max) : most);
        }
        if (skip != null) {
            query.offset(skip);
        }
    }

    // ------------------------------------------------------------------ where

    /**
     * Applies {@code "where"}: an object (every entry must match) or an array of objects (every one must match;
     * alternatives go in {@code {"or": [...]}}).
     *
     * @param element the conditions, or {@code null}
     */
    void where(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (!element.isJsonObject() && !element.isJsonArray()) {
            warn("where expects an object or an array of objects, not " + element);
            return;
        }
        condition(element, "AND", "AND");
    }

    /**
     * Adds a condition: every entry of an object must match ({@code AND}); the conditions of an array are joined by
     * {@code op}, each object inside it counting as one condition. {@code first} joins the first predicate to what
     * came before.
     *
     * @param element an object or an array
     * @param first how the first predicate joins what came before ({@code AND} or {@code OR})
     * @param op how the conditions of an array are joined
     * @return whether a predicate was added
     */
    private boolean condition(JsonElement element, String first, String op) {
        if (depth >= MAX_DEPTH) {
            warn("conditions nested more than " + MAX_DEPTH + " levels deep");
            return false;
        }
        depth++;
        try {
            return group(element, first, op);
        } finally {
            depth--;
        }
    }

    /**
     * The body of {@link #condition(JsonElement, String, String)}, once the depth is checked.
     *
     * @param element an object or an array
     * @param first how the first predicate joins what came before ({@code AND} or {@code OR})
     * @param op how the conditions of an array are joined
     * @return whether a predicate was added
     */
    private boolean group(JsonElement element, String first, String op) {
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            boolean group = object.size() > 1;
            if (group) {
                query.openParentheses();
            }
            boolean added = false;
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                added |= entry(entry.getKey(), entry.getValue(), added ? "AND" : first);
            }
            if (group) {
                query.closeParentheses();
            }
            return added;
        }
        JsonArray array = element.getAsJsonArray();
        boolean group = array.size() > 1;
        if (group) {
            query.openParentheses();
        }
        boolean added = false;
        for (JsonElement part : array) {
            if (part == null || !part.isJsonObject()) {
                warn("a condition must be an object, not " + part);
                continue;
            }
            added |= condition(part, added ? op : first, "AND");
        }
        if (group) {
            query.closeParentheses();
        }
        return added;
    }

    /**
     * One {@code "key": value} of a condition object.
     *
     * @param key a column, or {@code and}/{@code or} for a nested group
     * @param value the value, the operators or the nested conditions
     * @param prefix how the predicate joins what came before ({@code AND} or {@code OR})
     * @return whether a predicate was added
     */
    private boolean entry(String key, JsonElement value, String prefix) {
        String group = key.trim().toLowerCase(Locale.ROOT);
        if ((group.equals("and") || group.equals("or")) && field(key) == null) {
            if (value == null || (!value.isJsonArray() && !value.isJsonObject())) {
                warn("\"" + key + "\" expects an array of conditions or an object, not " + value);
                return false;
            }
            if (value.isJsonObject() && group.equals("or")) {
                // {"or": {"a": 1, "b": 2}}: each entry is one alternative
                JsonArray alternatives = new JsonArray();
                for (Map.Entry<String, JsonElement> item : value.getAsJsonObject().entrySet()) {
                    JsonObject single = new JsonObject();
                    single.add(item.getKey(), item.getValue());
                    alternatives.add(single);
                }
                value = alternatives;
            }
            return condition(value, prefix, group.toUpperCase(Locale.ROOT));
        }
        Field field = field(key);
        if (field == null) {
            warn("unknown column \"" + key + "\" in where");
            return false;
        }
        String column = field.getAnnotation(Column.class).value();
        if (value == null || value.isJsonNull()) {
            return add(prefix, column, "IS NULL", null, false);
        }
        if (value.isJsonArray() && whole(field)) {
            // an array or List field stores the whole list, so the array is the value to compare with
            Object converted = value(field, value, key);
            if (converted == null) {
                return false;
            }
            return add(prefix, column, "=", converted, true);
        }
        if (value.isJsonArray()) {
            List<Object> values = values(field, value.getAsJsonArray(), key);
            if (values == null) {
                return false;
            }
            return add(prefix, column, "IN", values, true);
        }
        if (value.isJsonObject()) {
            return operators(field, column, key, value.getAsJsonObject(), prefix);
        }
        Object converted = value(field, value, key);
        if (converted == null) {
            return false;
        }
        return add(prefix, column, "=", converted, true);
    }

    /**
     * {@code {">=": 18, "<": 65}}: every operator must match.
     *
     * @param field the model field
     * @param column the column name
     * @param key the name the JSON used, for warnings
     * @param json the operators and their values
     * @param prefix how the predicate joins what came before ({@code AND} or {@code OR})
     * @return whether a predicate was added
     */
    private boolean operators(Field field, String column, String key, JsonObject json, String prefix) {
        if (json.size() == 0) {
            warn("no operator for \"" + key + "\"");
            return false;
        }
        if (json.size() > 1) {
            query.openParentheses();
        }
        boolean added = false;
        for (Map.Entry<String, JsonElement> entry : json.entrySet()) {
            added |= operator(field, column, key, entry.getKey(), entry.getValue(), added ? "AND" : prefix);
        }
        if (json.size() > 1) {
            query.closeParentheses();
        }
        return added;
    }

    /**
     * Adds one {@code "operator": value} predicate, such as {@code ">=": 18}, {@code "in": [1, 2]}, {@code "between": [1, 9]} or {@code "null": true}.
     *
     * @param field the model field
     * @param column the column name
     * @param key the name the JSON used, for warnings
     * @param rawOperator the operator as written
     * @param value the value
     * @param prefix how the predicate joins what came before ({@code AND} or {@code OR})
     * @return whether a predicate was added
     */
    private boolean operator(Field field, String column, String key, String rawOperator, JsonElement value, String prefix) {
        String op = rawOperator.trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        if (op.equals("NULL")) {
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
                warn("\"null\" of \"" + key + "\" must be true or false, not " + value);
                return false;
            }
            return add(prefix, column, value.getAsBoolean() ? "IS NULL" : "IS NOT NULL", null, false);
        }
        if (op.equals("!=")) {
            op = "<>";
        }
        if (NOT_IN_JSON.contains(op)) {
            warn("operator \"" + rawOperator + "\" of \"" + key + "\" is not available in JSON queries");
            return false;
        }
        if (PATTERN.contains(op)) {
            if (!textual(field)) {
                warn("operator \"" + rawOperator + "\" of \"" + key + "\" only applies to text columns");
                return false;
            }
            if (value != null && value.isJsonPrimitive() && value.getAsString().length() > MAX_PATTERN) {
                warn("the pattern of \"" + key + "\" is longer than " + MAX_PATTERN + " characters");
                return false;
            }
        }
        if (NO_VALUE.contains(op) || !dialect.allowsOperator(op)) {
            warn("operator \"" + rawOperator + "\" of \"" + key + "\" is not accepted by " + query.getDatabase().getName()
                    + " (use {\"null\": true} for IS NULL)");
            return false;
        }
        boolean list = op.equals("IN") || op.equals("NOT IN");
        boolean between = op.equals("BETWEEN");
        if (list || between) {
            if (value == null || !value.isJsonArray() || (between && value.getAsJsonArray().size() != 2)) {
                warn("\"" + rawOperator + "\" of \"" + key + "\" expects " + (between ? "an array of two values" : "an array")
                        + ", not " + value);
                return false;
            }
            List<Object> values = values(field, value.getAsJsonArray(), key);
            if (values == null) {
                return false;
            }
            return add(prefix, column, op, between ? values.toArray() : values, true);
        }
        boolean wholeList = value != null && value.isJsonArray() && whole(field) && (op.equals("=") || op.equals("<>"));
        if (!wholeList && (value == null || value.isJsonNull() || !value.isJsonPrimitive())) {
            warn("\"" + rawOperator + "\" of \"" + key + "\" expects one value, not " + value);
            return false;
        }
        Object converted = value(field, value, key);
        if (converted == null) {
            return false;
        }
        return add(prefix, column, op, converted, true);
    }

    /**
     * Whether the field holds a whole list (an array or a {@code List}), compared as one value.
     *
     * @param field the model field
     * @return {@code true} for an array or a {@code List}
     */
    private static boolean whole(Field field) {
        return field.getType().isArray() || List.class.isAssignableFrom(field.getType());
    }

    /**
     * Whether the column is stored as text, so that {@code like}-style operators apply to it: text, characters,
     * enums, JSON values, arrays and lists, and models stored as JSON (not references, which are ids).
     *
     * @param field the model field
     * @return {@code true} for a text column
     */
    private static boolean textual(Field field) {
        Class<?> type = field.getType();
        return type == String.class || type == Character.class || type == char.class || type.isEnum() || whole(field)
                || JsonElement.class.isAssignableFrom(type)
                || (Model.class.isAssignableFrom(type) && !ModelUtil.isForeign(field.getAnnotation(Column.class)));
    }

    /**
     * Adds one predicate, unless the query already has {@link #MAX_CONDITIONS}.
     *
     * @param prefix how it joins what came before ({@code AND} or {@code OR})
     * @param column the column name
     * @param op the operator
     * @param value the value, values or {@code null}
     * @param hasValue whether the operator takes a value
     * @return whether it was added
     */
    private boolean add(String prefix, String column, String op, Object value, boolean hasValue) {
        if (conditions >= MAX_CONDITIONS) {
            if (conditions++ == MAX_CONDITIONS) {
                warn("more than " + MAX_CONDITIONS + " conditions; the rest are left out");
            }
            return false;
        }
        conditions++;
        query.where(prefix, column, op, value, false, hasValue);
        return true;
    }

    /**
     * A JSON value converted to the field type, or {@code null} after a warning.
     *
     * @param field the model field
     * @param value the JSON value
     * @param key the name the JSON used, for warnings
     * @return the converted value
     */
    private Object value(Field field, JsonElement value, String key) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() && value.getAsString().indexOf('\u0000') >= 0) {
            warn("value of \"" + key + "\" contains a NUL character");
            return null;
        }
        Object converted = ModelUtil.getQuery(null, new ArrayList<>(), field, value, true);
        if (converted == null) {
            warn("value " + value + " of \"" + key + "\" is not a valid " + field.getType().getSimpleName());
        }
        return converted;
    }

    /**
     * Every value of an array converted, or {@code null} after a warning (nested arrays and objects are refused).
     *
     * @param field the model field
     * @param array the JSON values
     * @param key the name the JSON used, for warnings
     * @return the converted values
     */
    private List<Object> values(Field field, JsonArray array, String key) {
        if (array.size() > MAX_VALUES) {
            warn("\"" + key + "\" has " + array.size() + " values, more than " + MAX_VALUES);
            return null;
        }
        List<Object> values = new ArrayList<>();
        for (JsonElement item : array) {
            if (item == null || item.isJsonNull() || !item.isJsonPrimitive()) {
                warn("the values of \"" + key + "\" must be plain values, not " + item);
                return null;
            }
            Object converted = value(field, item, key);
            if (converted == null) {
                return null;
            }
            values.add(converted);
        }
        return values;
    }

    // ------------------------------------------------------------------ joins

    /**
     * Applies {@code "join"}: {@code {"table": ..., "type": "inner|left|right", "on": {"localColumn": "joinedColumn"}}}, or an array of those. Only allowed tables may be joined.
     *
     * @param element the join or joins, or {@code null}
     */
    void join(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonArray()) {
            for (JsonElement item : element.getAsJsonArray()) {
                join(item);
            }
            return;
        }
        if (!element.isJsonObject()) {
            warn("join expects an object or an array of objects, not " + element);
            return;
        }
        JsonObject json = element.getAsJsonObject();
        JsonElement tableElement = json.get("table");
        if (tableElement == null || !tableElement.isJsonPrimitive()) {
            warn("join without \"table\": " + json);
            return;
        }
        String table = allowedTable(tableElement.getAsString());
        if (table == null) {
            warn("join to table \"" + tableElement.getAsString() + "\" is not allowed: the model does not reference it"
                    + " through a foreign key (allow it with allowJsonJoins)");
            return;
        }
        String type = "INNER";
        JsonElement typeElement = json.get("type");
        if (typeElement != null && !typeElement.isJsonNull()) {
            type = typeElement.isJsonPrimitive() ? typeElement.getAsString().trim().toUpperCase(Locale.ROOT) : "";
            if (!type.equals("INNER") && !type.equals("LEFT") && !type.equals("RIGHT")) {
                warn("join type must be \"inner\", \"left\" or \"right\", not " + typeElement);
                return;
            }
        }
        JsonElement on = json.get("on");
        if (on == null || !on.isJsonObject() || on.getAsJsonObject().size() == 0) {
            warn("join to \"" + table + "\" needs \"on\": {\"localColumn\": \"joinedColumn\", ...}");
            return;
        }
        List<String> pairs = new ArrayList<>();
        for (Map.Entry<String, JsonElement> pair : on.getAsJsonObject().entrySet()) {
            String local = localJoinColumn(pair.getKey());
            JsonElement other = pair.getValue();
            String foreign = other != null && other.isJsonPrimitive() ? other.getAsString().trim() : null;
            if (local == null) {
                warn("join to \"" + table + "\": \"" + pair.getKey() + "\" is not a selectable model column or a column of"
                        + " a table joined before");
                return;
            }
            if (foreign == null || !IDENTIFIER.matcher(foreign).matches()) {
                warn("join to \"" + table + "\": " + other + " is not a column name");
                return;
            }
            Class<?> joinedModel = joinedModel(table);
            if (joinedModel != null) {
                String selectable = selectableColumn(joinedModel, foreign);
                if (selectable == null) {
                    warn("join to \"" + table + "\": \"" + foreign + "\" is not a selectable column of "
                            + joinedModel.getSimpleName());
                    return;
                }
                foreign = selectable;
            }
            pairs.add(Query.parseColumn(table, foreign, dialect) + " = " + local);
        }
        query.joinRaw(type + " JOIN", table, String.join(" AND ", pairs));
        joined.add(table);
    }

    /**
     * {@code column} of the model, or {@code table.column} of a table joined before, quoted; or {@code null}.
     *
     * @param name {@code column} or {@code table.column}
     * @return the quoted column
     */
    private String localJoinColumn(String name) {
        String text = name.trim();
        int dot = text.indexOf('.');
        if (dot < 0) {
            Field field = field(text);
            return field == null ? null : Query.parseColumn(query.getTable(), field.getAnnotation(Column.class).value(), dialect);
        }
        String table = text.substring(0, dot);
        String column = text.substring(dot + 1);
        for (String earlier : joined) {
            if (earlier.equalsIgnoreCase(table) && IDENTIFIER.matcher(column).matches()) {
                Class<?> joinedModel = joinedModel(earlier);
                if (joinedModel != null) {
                    String selectable = selectableColumn(joinedModel, column);
                    return selectable == null ? null : Query.parseColumn(earlier, selectable, dialect);
                }
                return Query.parseColumn(earlier, column, dialect);
            }
        }
        if (table.equalsIgnoreCase(query.getTable())) {
            return localJoinColumn(column);
        }
        return null;
    }

    /**
     * The name of an allowed table (allowJsonJoins, or referenced through a foreign key), or {@code null}.
     *
     * @param table the table the JSON asks to join
     * @return the table name as allowed
     */
    private String allowedTable(String table) {
        for (String allowed : allowedJoins) {
            if (allowed.equalsIgnoreCase(table)) {
                return allowed;
            }
        }
        for (Field field : ModelUtil.getAllColumns(model)) {
            Column column = field.getAnnotation(Column.class);
            String foreign = ModelUtil.isForeign(column) ? ModelUtil.getForeignTable(column) : null;
            if (foreign != null && foreign.equalsIgnoreCase(table)) {
                return foreign;
            }
        }
        return null;
    }
}
