package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import github.alexozk.database.dialect.SQLiteDialect;
import github.alexozk.database.dialect.Dialect;
import java.io.File;
import java.sql.SQLException;

/**
 * SQLite connection to a database file ({@code jdbc:sqlite:path}) using {@link SQLiteDialect}.
 *
 * <p>The file is created when it does not exist; use {@code ":memory:"} for an in-memory database.
 * {@link #tryConnect(boolean, java.util.Properties)} opens the file read-only when requested.</p>
 *
 * <p>Foreign keys are enforced ({@code ON DELETE CASCADE}, {@code SET NULL}, rejected orphan rows), like on
 * PostgreSQL and MySQL: SQLite leaves them off unless the connection asks for them, so every connection is opened with
 * {@code foreign_keys=true} unless the given properties set {@code foreign_keys} themselves.</p>
 *
 * @author alexozekoski
 */
public class SQLite extends Database {

    /** JDBC sub-protocol: {@value}. */
    public static final String JDBC = "sqlite";
    
    /** Display name: {@value}. */
    public static final String NAME = "SQLite";

    /** Shared dialect instance. */
    public static final Dialect DIALECT = new SQLiteDialect();

    /**
     * Creates a connection from a JSON configuration; {@code database} is the file path.
     *
     * @param json the configuration
     */
    public SQLite(JsonObject json) {
        super(json);
        setJdbc(JDBC);
    }

    /**
     * Creates a connection to a database file.
     *
     * @param database the file path, or {@code ":memory:"}
     */
    public SQLite(String database) {
        super(JDBC, null, null, null, null, database);
    }

    /**
     * Creates a connection to a database file.
     *
     * @param file the file (its absolute path is used)
     */
    public SQLite(File file) {
        super(JDBC, null, null, null, null, file.getAbsolutePath());
    }

    /**
     * Creates a connection with the generic signature; only {@code database} (the file path) is used.
     *
     * @param host ignored, usually {@code null}
     * @param port ignored, usually {@code null}
     * @param user ignored, usually {@code null}
     * @param password ignored, usually {@code null}
     * @param database the file path
     */
    public SQLite(String host, Integer port, String user, String password, String database) {
        super(JDBC, host, port, user, password, database);
    }

    /** Creates an unconfigured connection. */
    public SQLite() {
        setJdbc(JDBC);
    }

//    @Override
//    public int tryExecuteUpdate(QueryBuild query) throws SQLException {
//        return tryExecuteUpdate(query.toString());
//    }
//    
    /**
     * Opens the database file with foreign keys enforced; a read-only request opens it with {@code open_mode=1}.
     *
     * @param readOnly {@code true} to open the file read-only
     * @param props driver properties, or {@code null} (never modified); {@code foreign_keys=false} turns foreign key
     * enforcement off
     * @throws SQLException if the file cannot be opened
     */
    @Override
    public void tryConnect(boolean readOnly, java.util.Properties props) throws SQLException {
        java.util.Properties effective = new java.util.Properties();
        if (props != null) {
            effective.putAll(props); // copy: never change the caller's Properties
        }
        if (readOnly && !effective.containsKey("open_mode")) {
            effective.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
        }
        if (!effective.containsKey("foreign_keys")) {
            // SQLite ignores PRAGMA foreign_keys inside a transaction, so it is set when the connection opens
            effective.setProperty("foreign_keys", "true");
        }
        super.tryConnect(readOnly, effective);
    }

    /**
     * Drops every table with foreign key enforcement suspended, so the order of the tables does not matter (a parent
     * table that still has rows referencing it could not be dropped otherwise).
     *
     * @throws SQLException if a table cannot be dropped
     * @throws Exception on any other failure
     */
    @Override
    public void dropAllTables() throws SQLException, Exception {
        java.sql.Connection connection = getConnection();
        boolean foreignKeys = "1".equals(firstString("PRAGMA foreign_keys", "foreign_keys"));
        pragmas(connection, foreignKeys ? "PRAGMA foreign_keys = OFF" : null);
        try {
            super.dropAllTables();
        } finally {
            pragmas(connection, foreignKeys ? "PRAGMA foreign_keys = ON" : null);
        }
    }

    /**
     * The database of SQLite is a file path, written into the URL as is. sqlite-jdbc reads what follows a {@code ?}
     * in it as connection settings (pragmas such as {@code enable_load_extension}), so a path with {@code ?} is
     * refused.
     *
     * @param database the file path, or {@code :memory:}
     * @return the path, unchanged
     * @throws SQLException (SQL state {@code 08001}) when the path contains {@code ?}
     */
    @Override
    protected String urlDatabase(String database) throws SQLException {
        if (database.indexOf('?') >= 0) {
            throw new SQLException("Invalid SQLite database path \"" + database + "\": the driver would read what follows"
                    + " '?' as connection settings", "08001");
        }
        return database;
    }

    @Override
    public Dialect getDialect() {
        return DIALECT;
    }

    /**
     * Deletes the database file.
     *
     * @return {@code true} when the file was deleted
     */
    @Override
    public boolean tryDropDatabase() throws SQLException {
        File file = new File(getDatabase());
        return file.delete();
    }

    /**
     * Not supported: SQLite creates the file on connect.
     *
     * @param database ignored
     * @return always {@code false}
     */
    @Override
    public boolean tryCreateDatabase(String database) throws SQLException {
        return false;
    }

    @Override
    public long length() {
        return new File(getDatabase()).length();
    }

    @Override
    public String getName() {
        return NAME;
    }

    /**
     * Runs the whole script: the SQLite driver executes every statement only through
     * {@link java.sql.Statement#executeUpdate(String)}.
     */
    @Override
    protected void tryExecuteScript(String script) throws SQLException, Exception {
        executeStatement(statement -> {
            printQuery(script, statement);
            statement.executeUpdate(script);
        });
    }

    /**
     * Reads {@code sqlite_sequence} for {@code AUTOINCREMENT} tables, or the highest value of the column otherwise.
     */
    @Override
    public Long getNextSequecialId(String table, String column) {
        try {
            return Math.addExact(Math.max(sequenceValue(table), maxValue(table, column)), 1);
        } catch (ArithmeticException full) {
            return null; // the ids reached Long.MAX_VALUE: there is no next one
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return null;
        }
    }

    /**
     * Reserves the next value of an {@code AUTOINCREMENT} table by advancing {@code sqlite_sequence}, so the next
     * insert receives a higher id. Tables without {@code AUTOINCREMENT} have no sequence to advance: the next value is
     * only returned.
     */
    @Override
    public Long getNextSequecialIdAndIncrement(String table, String column) {
        Long[] next = new Long[1];
        try {
            executeTransaction(db -> {
                long value = Math.addExact(Math.max(sequenceValue(table), maxValue(table, column)), 1);
                if (hasSequenceTable() && tryExecuteUpdate("UPDATE sqlite_sequence SET seq = ? WHERE name = ?",
                        value, table) == 0 && isAutoincrement(table)) {
                    tryExecuteUpdate("INSERT INTO sqlite_sequence (name, seq) VALUES (?, ?)", table, value);
                }
                next[0] = value;
            });
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return null;
        }
        return next[0];
    }

    /**
     * The last id {@code AUTOINCREMENT} gave a table.
     *
     * @param table the table name
     * @return the value in {@code sqlite_sequence}, or {@code 0}
     * @throws Exception if the query fails
     */
    private long sequenceValue(String table) throws Exception {
        if (!hasSequenceTable()) {
            return 0;
        }
        JsonArray rows = tryExecuteAsJsonObject("SELECT seq FROM sqlite_sequence WHERE name = ?", table)
                .getAsJsonArray("body");
        return rows.size() == 0 || rows.get(0).getAsJsonObject().get("seq").isJsonNull() ? 0
                : rows.get(0).getAsJsonObject().get("seq").getAsLong();
    }

    /** Reads the declared types with {@code PRAGMA table_info}, for example {@code VARCHAR(80)}. */
    @Override
    protected java.util.Map<String, String> getDeclaredColumnTypes(String table) throws SQLException {
        java.util.Map<String, String> types = new java.util.HashMap<>();
        JsonArray rows = tryExecuteAsJson("PRAGMA table_info(" + Dialect.quoteName(getDialect(), table) + ")");
        for (int i = 0; i < rows.size(); i++) {
            JsonObject row = rows.get(i).getAsJsonObject();
            types.put(row.get("name").getAsString(), row.get("type").getAsString());
        }
        return types;
    }

    /**
     * Rebuilds the table following the procedure of the SQLite ALTER TABLE documentation: a new table is created with
     * the new column types, the rows are copied, the old table is dropped and the new one renamed. Primary key and
     * {@code AUTOINCREMENT} (with its sequence), {@code NOT NULL}, defaults, {@code UNIQUE} constraints, foreign
     * keys, indexes and triggers are recreated. Tables with {@code CHECK}, {@code COLLATE} or generated columns are
     * refused, because those clauses cannot be rebuilt from the catalog.
     */
    @Override
    public java.util.List<String> getRebuildTableQueries(github.alexozk.database.migration.Table table,
            github.alexozk.database.migration.Column[] changed) throws SQLException {
        java.util.Map<String, String> newTypes = new java.util.HashMap<>();
        for (github.alexozk.database.migration.Column column : changed) {
            newTypes.put(column.getName(), column.getTarget().getType());
        }
        return rebuildQueries(table.getName(), newTypes, java.util.Collections.emptySet(), java.util.Collections.emptyMap());
    }

    /**
     * Rebuilds the table as {@link #getRebuildTableQueries} does, with the {@code NOT NULL} and {@code DEFAULT} of
     * the changed columns taken from the model; a {@code UNIQUE} over a changed column alone is dropped when the model
     * no longer asks for it and created (as the index {@code <table>_<column>_key}) when it does.
     */
    @Override
    public java.util.List<String> getRebuildFlagsQueries(github.alexozk.database.migration.Table table,
            github.alexozk.database.migration.Column[] changed) throws SQLException {
        java.util.Map<String, github.alexozk.database.migration.Column> flags = new java.util.HashMap<>();
        for (github.alexozk.database.migration.Column column : changed) {
            flags.put(column.getName(), column.getTarget());
        }
        return rebuildQueries(table.getName(), java.util.Collections.emptyMap(), java.util.Collections.emptySet(), flags);
    }

    /**
     * {@code ALTER TABLE ... DROP COLUMN} for each column, or a table rebuild (see
     * {@link #getRebuildTableQueries}) when a dropped column is part of the primary key, an index, a {@code UNIQUE}
     * constraint or a foreign key, which SQLite refuses to drop directly.
     */
    @Override
    public java.util.List<String> getDropColumnsQueries(github.alexozk.database.migration.Table table,
            github.alexozk.database.migration.Column[] dropped) throws SQLException {
        Dialect dialect = getDialect();
        String quoted = Dialect.quoteName(dialect, table.getName());
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (github.alexozk.database.migration.Column column : dropped) {
            names.add(column.getName());
        }
        java.util.List<String> statements = new java.util.ArrayList<>();
        if (names.isEmpty()) {
            return statements;
        }
        if (referencedColumns(table.getName()).stream().anyMatch(names::contains)) {
            return rebuildQueries(table.getName(), java.util.Collections.emptyMap(), names, java.util.Collections.emptyMap());
        }
        for (String column : names) {
            statements.add("ALTER TABLE " + quoted + " DROP COLUMN " + Dialect.quoteName(dialect, column));
        }
        return statements;
    }

    /**
     * Columns used by the primary key, an index, a UNIQUE constraint or a foreign key.
     *
     * @param name the table name
     * @return the columns of this table that foreign keys of other tables reference
     * @throws SQLException if the schema cannot be read
     */
    private java.util.Set<String> referencedColumns(String name) throws SQLException {
        Dialect dialect = getDialect();
        String quoted = Dialect.quoteName(dialect, name);
        java.util.Set<String> used = new java.util.HashSet<>();
        JsonArray info = tryExecuteAsJson("PRAGMA table_info(" + quoted + ")");
        for (int i = 0; i < info.size(); i++) {
            JsonObject row = info.get(i).getAsJsonObject();
            if (row.get("pk").getAsInt() > 0) {
                used.add(row.get("name").getAsString());
            }
        }
        JsonArray indexes = tryExecuteAsJson("PRAGMA index_list(" + quoted + ")");
        for (int i = 0; i < indexes.size(); i++) {
            used.addAll(indexColumns(indexes.get(i).getAsJsonObject().get("name").getAsString()));
        }
        JsonArray foreign = tryExecuteAsJson("PRAGMA foreign_key_list(" + quoted + ")");
        for (int i = 0; i < foreign.size(); i++) {
            used.add(foreign.get(i).getAsJsonObject().get("from").getAsString());
        }
        return used;
    }

    /**
     * The columns of an index, in order.
     *
     * @param index the index name
     * @return the column names
     * @throws SQLException if the index cannot be read
     */
    private java.util.List<String> indexColumns(String index) throws SQLException {
        JsonArray parts = tryExecuteAsJson("PRAGMA index_info(" + Dialect.quoteName(getDialect(), index) + ")");
        java.util.TreeMap<Integer, String> columns = new java.util.TreeMap<>();
        for (int i = 0; i < parts.size(); i++) {
            JsonObject part = parts.get(i).getAsJsonObject();
            if (!part.get("name").isJsonNull()) {
                columns.put(part.get("seqno").getAsInt(), part.get("name").getAsString());
            }
        }
        return new java.util.ArrayList<>(columns.values());
    }

    /**
     * The rebuild statements.
     *
     * @param newTypes new type by column name
     * @param dropped columns left out of the new table
     * @param flags model definition by column name, whose {@code NOT NULL}, {@code DEFAULT} and {@code UNIQUE}
     * replace the existing ones
     * @param name the table name
     * @return the statements, in order
     * @throws SQLException if the table structure cannot be read or the table cannot be rebuilt safely
     */
    private java.util.List<String> rebuildQueries(String name, java.util.Map<String, String> newTypes,
            java.util.Set<String> dropped, java.util.Map<String, github.alexozk.database.migration.Column> flags)
            throws SQLException {
        Dialect dialect = getDialect();
        String quoted = Dialect.quoteName(dialect, name);
        String temporary = Dialect.quoteName(dialect, name + "__migration");
        String createSql = firstString("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = "
                + dialect.stringLiteral(name), "sql");
        if (createSql == null) {
            throw new SQLException("Table " + name + " not found");
        }
        // keywords are searched outside quoted identifiers and string literals
        String code = createSql.replaceAll("'(?:[^']|'')*'|\"(?:[^\"]|\"\")*\"|`[^`]*`|\\[[^\\]]*\\]", "_")
                .toUpperCase(java.util.Locale.ROOT);
        boolean hidden = false;
        JsonArray extended = tryExecuteAsJson("PRAGMA table_xinfo(" + quoted + ")");
        for (int i = 0; i < extended.size(); i++) {
            hidden |= extended.get(i).getAsJsonObject().get("hidden").getAsInt() != 0;
        }
        if (hidden || code.matches("(?s).*\\b(CHECK|COLLATE)\\b.*")) {
            String what = !dropped.isEmpty() ? "or drop " + dropped
                    : !newTypes.isEmpty() ? "the type of " + newTypes.keySet() : "NOT NULL, UNIQUE or DEFAULT of " + flags.keySet();
            throw new SQLException("Table " + name + " has CHECK, COLLATE or generated columns: change " + what + " by hand");
        }
        boolean autoincrement = code.matches("(?s).*\\bAUTOINCREMENT\\b.*");
        String options = code.substring(code.lastIndexOf(')') + 1).trim();

        JsonArray info = tryExecuteAsJson("PRAGMA table_info(" + quoted + ")");
        java.util.List<String> columns = new java.util.ArrayList<>();
        java.util.List<String> definitions = new java.util.ArrayList<>();
        java.util.TreeMap<Integer, String> primary = new java.util.TreeMap<>();
        for (int i = 0; i < info.size(); i++) {
            JsonObject row = info.get(i).getAsJsonObject();
            if (row.get("pk").getAsInt() > 0 && !dropped.contains(row.get("name").getAsString())) {
                primary.put(row.get("pk").getAsInt(), Dialect.quoteName(dialect, row.get("name").getAsString()));
            }
        }
        for (int i = 0; i < info.size(); i++) {
            JsonObject row = info.get(i).getAsJsonObject();
            String column = row.get("name").getAsString();
            if (dropped.contains(column)) {
                continue;
            }
            String type = newTypes.containsKey(column) ? newTypes.get(column) : row.get("type").getAsString();
            StringBuilder definition = new StringBuilder(Dialect.quoteName(dialect, column));
            if (!type.isEmpty()) {
                definition.append(' ').append(type);
            }
            if (primary.size() == 1 && primary.containsValue(Dialect.quoteName(dialect, column))) {
                definition.append(" PRIMARY KEY");
                if (autoincrement) {
                    definition.append(" AUTOINCREMENT");
                }
            }
            github.alexozk.database.migration.Column target = flags.get(column);
            if (target != null ? target.isNotnull() : row.get("notnull").getAsInt() == 1) {
                definition.append(" NOT NULL");
            }
            String defaultValue = target != null ? target.getDefaultValue()
                    : row.get("dflt_value").isJsonNull() ? null : row.get("dflt_value").getAsString();
            if (defaultValue != null) {
                definition.append(" DEFAULT ").append(defaultValue);
            }
            columns.add(Dialect.quoteName(dialect, column));
            definitions.add(definition.toString());
        }
        if (primary.size() > 1) {
            definitions.add("PRIMARY KEY (" + String.join(", ", primary.values()) + ")");
        }
        JsonArray indexes = tryExecuteAsJson("PRAGMA index_list(" + quoted + ")");
        java.util.Set<String> uniqueNotWanted = new java.util.HashSet<>(); // unique indexes the model no longer wants
        java.util.Set<String> uniqueColumns = new java.util.HashSet<>(); // columns that stay unique on their own
        for (int i = 0; i < indexes.size(); i++) {
            JsonObject index = indexes.get(i).getAsJsonObject();
            if (index.get("unique").getAsInt() != 1 || "pk".equals(index.get("origin").getAsString())) {
                continue;
            }
            java.util.List<String> unique = indexColumns(index.get("name").getAsString());
            if (unique.size() == 1 && flags.containsKey(unique.get(0))) {
                if (flags.get(unique.get(0)).isUnique()) {
                    uniqueColumns.add(unique.get(0));
                } else {
                    uniqueNotWanted.add(index.get("name").getAsString());
                }
            }
        }
        for (int i = 0; i < indexes.size(); i++) {
            JsonObject index = indexes.get(i).getAsJsonObject();
            if ("u".equals(index.get("origin").getAsString())) {
                java.util.List<String> unique = indexColumns(index.get("name").getAsString());
                if (unique.stream().anyMatch(dropped::contains) || uniqueNotWanted.contains(index.get("name").getAsString())) {
                    continue;
                }
                java.util.List<String> quotedColumns = new java.util.ArrayList<>();
                for (String column : unique) {
                    quotedColumns.add(Dialect.quoteName(dialect, column));
                }
                definitions.add("UNIQUE (" + String.join(", ", quotedColumns) + ")");
            }
        }
        JsonArray foreign = tryExecuteAsJson("PRAGMA foreign_key_list(" + quoted + ")");
        java.util.TreeMap<Integer, JsonObject[]> keys = new java.util.TreeMap<>();
        for (int i = 0; i < foreign.size(); i++) {
            JsonObject key = foreign.get(i).getAsJsonObject();
            int id = key.get("id").getAsInt();
            JsonObject[] parts = keys.computeIfAbsent(id, k -> new JsonObject[foreign.size()]);
            parts[key.get("seq").getAsInt()] = key;
        }
        for (JsonObject[] parts : keys.values()) {
            java.util.List<String> from = new java.util.ArrayList<>();
            java.util.List<String> to = new java.util.ArrayList<>();
            JsonObject first = null;
            boolean usesDropped = false;
            for (JsonObject part : parts) {
                if (part != null && dropped.contains(part.get("from").getAsString())) {
                    usesDropped = true;
                }
                github.alexozk.database.migration.Column target = part == null ? null : flags.get(part.get("from").getAsString());
                if (target != null && target.isReferenceList()) {
                    usesDropped = true; // a JSON array of ids cannot carry a foreign key
                }
            }
            if (usesDropped) {
                continue;
            }
            for (JsonObject part : parts) {
                if (part == null) {
                    continue;
                }
                first = first == null ? part : first;
                from.add(Dialect.quoteName(dialect, part.get("from").getAsString()));
                if (!part.get("to").isJsonNull()) {
                    to.add(Dialect.quoteName(dialect, part.get("to").getAsString()));
                }
            }
            StringBuilder key = new StringBuilder("FOREIGN KEY (").append(String.join(", ", from)).append(") REFERENCES ")
                    .append(Dialect.quoteName(dialect, first.get("table").getAsString()));
            if (to.size() == from.size()) {
                key.append(" (").append(String.join(", ", to)).append(")");
            }
            for (String action : new String[]{"on_update", "on_delete"}) {
                String value = first.get(action).getAsString();
                if (!"NO ACTION".equalsIgnoreCase(value)) {
                    key.append(action.equals("on_update") ? " ON UPDATE " : " ON DELETE ").append(value);
                }
            }
            definitions.add(key.toString());
        }

        java.util.List<String> statements = new java.util.ArrayList<>();
        statements.add("CREATE TABLE " + temporary + " (" + String.join(", ", definitions) + ")"
                + (options.isEmpty() ? "" : " " + options));
        statements.add("INSERT INTO " + temporary + " (" + String.join(", ", columns) + ") SELECT "
                + String.join(", ", columns) + " FROM " + quoted);
        statements.add("DROP TABLE " + quoted);
        statements.add("ALTER TABLE " + temporary + " RENAME TO " + quoted);
        JsonArray schema = tryExecuteAsJson("SELECT type, name, sql FROM sqlite_master WHERE type IN ('index', 'trigger')"
                + " AND tbl_name = " + dialect.stringLiteral(name) + " AND sql IS NOT NULL ORDER BY type");
        for (int i = 0; i < schema.size(); i++) {
            JsonObject object = schema.get(i).getAsJsonObject();
            if ("index".equals(object.get("type").getAsString())
                    && (indexColumns(object.get("name").getAsString()).stream().anyMatch(dropped::contains)
                    || uniqueNotWanted.contains(object.get("name").getAsString()))) {
                continue; // the index only existed for a dropped column, or the model no longer wants it unique
            }
            statements.add(object.get("sql").getAsString());
        }
        for (java.util.Map.Entry<String, github.alexozk.database.migration.Column> entry : flags.entrySet()) {
            if (entry.getValue().isUnique() && !uniqueColumns.contains(entry.getKey())) {
                statements.add("CREATE UNIQUE INDEX " + Dialect.quoteName(dialect, name + "_" + entry.getKey() + "_key")
                        + " ON " + quoted + " (" + Dialect.quoteName(dialect, entry.getKey()) + ")");
            }
        }
        if (autoincrement && sequenceTableExists()) {
            String sequence = firstString("SELECT seq FROM sqlite_sequence WHERE name = " + dialect.stringLiteral(name), "seq");
            if (sequence != null) {
                String literal = dialect.stringLiteral(name);
                statements.add("UPDATE sqlite_sequence SET seq = " + Long.parseLong(sequence) + " WHERE name = " + literal
                        + " AND seq < " + Long.parseLong(sequence));
                statements.add("INSERT INTO sqlite_sequence (name, seq) SELECT " + literal + ", " + Long.parseLong(sequence)
                        + " WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name = " + literal + ")");
            }
        }
        return statements;
    }

    /**
     * Turns foreign key enforcement off and the legacy rename mode on while the statements run: SQLite ignores
     * {@code PRAGMA foreign_keys} inside a transaction, and the legacy mode keeps views and triggers of other tables
     * from being checked while the old table is gone.
     */
    @Override
    public void tryExecuteSchemaChange(java.util.List<String> statements) throws SQLException, Exception {
        java.sql.Connection connection = getConnection();
        boolean foreignKeys = "1".equals(firstString("PRAGMA foreign_keys", "foreign_keys"));
        String legacy = firstString("PRAGMA legacy_alter_table", "legacy_alter_table");
        pragmas(connection, foreignKeys ? "PRAGMA foreign_keys = OFF" : null, "PRAGMA legacy_alter_table = ON");
        try {
            super.tryExecuteSchemaChange(statements);
        } finally {
            pragmas(connection, "PRAGMA legacy_alter_table = " + ("1".equals(legacy) ? "ON" : "OFF"),
                    foreignKeys ? "PRAGMA foreign_keys = ON" : null);
        }
    }

    /**
     * Runs {@code PRAGMA} statements outside any transaction (SQLite ignores some pragmas inside one), restoring the auto-commit mode afterwards.
     *
     * @param connection the connection
     * @param pragmas the statements; {@code null} entries are skipped
     * @throws SQLException if a statement fails
     */
    private static void pragmas(java.sql.Connection connection, String... pragmas) throws SQLException {
        boolean auto = connection.getAutoCommit();
        connection.setAutoCommit(true);
        try (java.sql.Statement statement = connection.createStatement()) {
            for (String pragma : pragmas) {
                if (pragma != null) {
                    statement.execute(pragma);
                }
            }
        } finally {
            connection.setAutoCommit(auto);
        }
    }

    /**
     * Whether {@code sqlite_sequence} exists (it appears with the first {@code AUTOINCREMENT} table).
     *
     * @return {@code true} when it exists
     * @throws SQLException if the schema cannot be read
     */
    private boolean sequenceTableExists() throws SQLException {
        return tryExecuteAsJson("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_sequence'")
                .size() > 0;
    }

    /**
     * Runs a query and reads one column of its first row as text.
     *
     * @param query the SQL
     * @param column the column to read
     * @return the value, or {@code null} when there is no row or the value is {@code NULL}
     * @throws SQLException if the query fails
     */
    private String firstString(String query, String column) throws SQLException {
        JsonArray rows = tryExecuteAsJson(query);
        if (rows.size() == 0 || rows.get(0).getAsJsonObject().get(column).isJsonNull()) {
            return null;
        }
        return rows.get(0).getAsJsonObject().get(column).getAsString();
    }

    /**
     * {@code sqlite_sequence} is created with the first AUTOINCREMENT table and is not listed by JDBC metadata.
     *
     * @return whether {@code sqlite_sequence} exists
     * @throws Exception if the schema cannot be read
     */
    private boolean hasSequenceTable() throws Exception {
        return tryExecuteAsJson("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'sqlite_sequence'")
                .size() > 0;
    }

    /**
     * The largest value of a column.
     *
     * @param table the table name
     * @param column the column
     * @return the largest value, or {@code 0} for an empty table
     * @throws Exception if the query fails
     */
    private long maxValue(String table, String column) throws Exception {
        JsonArray rows = tryExecuteAsJson("SELECT COALESCE(MAX(" + Dialect.quoteName(getDialect(), column)
                + "), 0) AS seq FROM " + Dialect.quoteName(getDialect(), table));
        return rows.get(0).getAsJsonObject().get("seq").getAsLong();
    }

    /**
     * Whether a table was declared with {@code AUTOINCREMENT}.
     *
     * @param table the table name
     * @return {@code true} when its {@code CREATE TABLE} text says {@code AUTOINCREMENT}
     * @throws Exception if the schema cannot be read
     */
    private boolean isAutoincrement(String table) throws Exception {
        JsonArray rows = tryExecuteAsJsonObject("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?",
                table).getAsJsonArray("body");
        return rows.size() > 0 && rows.get(0).getAsJsonObject().get("sql").getAsString().toUpperCase(java.util.Locale.ROOT)
                .contains("AUTOINCREMENT");
    }

}
