package github.alexozk.database.query;

/** Kind of statement a clause is rendered for. */
public enum QueryType {
    /** SELECT or SELECT DISTINCT. */
    SELECT,
    /** INSERT INTO ... VALUES. */
    INSERT,
    /** UPDATE ... SET. */
    UPDATE,
    /** DELETE FROM. */
    DELETE;

    /**
     * Converts the legacy one-letter code used by {@link Query#build(char)}.
     *
     * @param type {@code S} or {@code C} (SELECT), {@code I}, {@code U} or {@code D}
     * @return the statement kind
     * @throws IllegalArgumentException for other codes
     */
    public static QueryType from(char type) {
        switch (type) {
            case 'S':
            case 'C':
                return SELECT;
            case 'I':
                return INSERT;
            case 'U':
                return UPDATE;
            case 'D':
                return DELETE;
            default:
                throw new IllegalArgumentException("Unsupported query type: " + type);
        }
    }
}
