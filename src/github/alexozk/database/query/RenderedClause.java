package github.alexozk.database.query;

import java.util.Objects;

/**
 * Immutable result of rendering a clause: SQL with {@code ?} placeholders and the values to bind, in order.
 */
public final class RenderedClause {

    /** Rendered SQL text with {@code ?} placeholders. */
    private final String query;
    /** Values bound to the placeholders, in order. */
    private final Object[] parameters;

    /**
     * Creates a rendered clause (the parameters are copied).
     *
     * @param query the SQL
     * @param parameters the values to bind
     */
    public RenderedClause(String query, Object... parameters) {
        this.query = Objects.requireNonNull(query, "query");
        this.parameters = Objects.requireNonNull(parameters, "parameters").clone();
    }

    /**
     * Returns the SQL.
     *
     * @return the SQL with {@code ?} placeholders
     */
    public String getQuery() {
        return query;
    }

    /**
     * Returns a copy of the values to bind.
     *
     * @return the parameters
     */
    public Object[] getParameters() {
        return parameters.clone();
    }

}
