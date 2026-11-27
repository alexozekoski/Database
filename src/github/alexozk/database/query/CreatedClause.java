package github.alexozk.database.query;

import java.util.Objects;

/**
 * A clause before rendering: a column (or raw SQL), an optional operator and its values.
 *
 * <p>Structured clauses are validated and quoted by the {@link github.alexozk.database.dialect.Dialect}; raw clauses
 * are inserted as written, so only their parameters may carry user input.</p>
 *
 * <pre>{@code
 * query.where(new CreatedClause("age", ">", 18));
 * query.where(CreatedClause.raw("LOWER(name) = LOWER(?)", "ANA"));
 * }</pre>
 *
 * @author alexo
 */
public class CreatedClause {

    /**
     * Creates a raw clause; avoids constructor ambiguity when the single parameter is a {@code String}.
     *
     * @param query the SQL fragment with {@code ?} placeholders
     * @param parameters the values to bind
     * @return the clause
     */
    public static CreatedClause raw(String query, Object... parameters) {
        return new CreatedClause(query, parameters);
    }

    /** SQL text of the clause, with {@code ?} for each parameter. */
    private String query;

    /** Operator of a column condition, or {@code null} for a raw clause. */
    private String operator;

    /** Values bound to the {@code ?} placeholders, in order. */
    private Object[] parameters;

    /** Whether the SQL text is used as written instead of being rendered by the dialect. */
    private boolean raw;

    /**
     * Creates a raw clause inserted as written.
     *
     * @param query the SQL fragment with {@code ?} placeholders
     * @param parameters the values to bind
     */
    public CreatedClause(String query, Object... parameters) {
        this.query = Objects.requireNonNull(query, "query");
        this.operator = null;
        this.parameters = Objects.requireNonNull(parameters, "parameters");
        this.raw = true;
    }

    /**
     * Creates a structured clause.
     *
     * @param query the column ({@code table.column} allowed)
     * @param operator the operator, sort direction or {@code null}
     * @param parameters the values
     */
    public CreatedClause(String query, String operator, Object... parameters) {
        this.query = Objects.requireNonNull(query, "query");
        this.operator = operator;
        this.parameters = Objects.requireNonNull(parameters, "parameters");
        this.raw = false;
    }

    /**
     * Returns the column or SQL fragment.
     *
     * @return the text
     */
    public String getQuery() {
        return query;
    }

    /**
     * Sets the column or SQL fragment.
     *
     * @param query the text
     */
    public void setQuery(String query) {
        this.query = query;
    }

    /**
     * Returns the operator (or sort direction).
     *
     * @return the operator, or {@code null}
     */
    public String getOperator() {
        return operator;
    }

    /**
     * Sets the operator (or sort direction).
     *
     * @param operator the operator
     */
    public void setOperator(String operator) {
        this.operator = operator;
    }

    /**
     * Returns the values.
     *
     * @return the values (not copied)
     */
    public Object[] getParameters() {
        return parameters;
    }

    /**
     * Sets the values.
     *
     * @param parameters the values
     */
    public void setParameters(Object[] parameters) {
        this.parameters = parameters;
    }

    /**
     * Returns whether the clause is raw SQL.
     *
     * @return the flag
     */
    public boolean isRaw() {
        return raw;
    }

    /**
     * Sets whether the clause is raw SQL.
     *
     * @param raw the flag
     */
    public void setRaw(boolean raw) {
        this.raw = raw;
    }

}
