package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import github.alexozk.database.dialect.PostgreSQLDialect;
import github.alexozk.database.dialect.Dialect;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;

/**
 * PostgreSQL connection ({@code jdbc:postgresql://host:port/database}) using {@link PostgreSQLDialect}.
 *
 * <p>Connect, socket and login timeouts and the application name are passed to the driver.</p>
 *
 * @author alexozekoski
 */
public class PostgreSQL extends Database {

    /** JDBC sub-protocol: {@value}. */
    public static final String JDBC = "postgresql";

    /** Display name: {@value}. */
    public static final String NAME = "PostgreSQL";

    /** Shared dialect instance. */
    public static final Dialect DIALECT = new PostgreSQLDialect();

    /**
     * Creates a connection from a JSON configuration (see {@link Database#create(JsonObject)}).
     *
     * @param json the configuration
     */
    public PostgreSQL(JsonObject json) {
        super(json);
        setJdbc(JDBC);
    }

    /**
     * Creates a connection.
     *
     * @param host the server host
     * @param port the server port, usually {@code 5432}
     * @param user the user name
     * @param password the password
     * @param database the database, or {@code null} to connect to the server only
     */
    public PostgreSQL(String host, Integer port, String user, String password, String database) {
        super(JDBC, host, port, user, password, database);
    }

    /** Creates an unconfigured connection. */
    public PostgreSQL() {
    }

    /**
     * PostgreSQL refuses the NUL character (U+0000) in text and fails the whole statement ("invalid byte sequence
     * for encoding UTF8: 0x00"). Text that comes from outside, such as a request path, a header or a message, can
     * carry it, so every NUL in a {@code String} parameter becomes U+FFFD (the Unicode replacement character)
     * before binding: the row is saved and the spot stays visible.
     *
     * @param value the value to bind
     * @return the value as JDBC expects it
     */
    @Override
    protected Object toJdbcValue(Object value) {
        if (value instanceof String && ((String) value).indexOf('\u0000') >= 0) {
            return ((String) value).replace('\u0000', '\uFFFD');
        }
        return super.toJdbcValue(value);
    }

    @Override
    protected void getConnectProps(String url, Properties props) {
        if (!props.containsKey("connectTimeout")) {
            props.put("connectTimeout", getConnectTimeout());
        }
        if (!props.containsKey("socketTimeout")) {
            props.put("socketTimeout", getSocketTimeout());
        }
        if (!props.containsKey("loginTimeout")) {
            props.put("loginTimeout", getLoginTimeout());
        }
        if (!props.containsKey("applicationName") && getApplicationName() != null) {
            props.put("ApplicationName", getApplicationName());
        }
        super.getConnectProps(url, props);
    }

    @Override
    protected String getConnectUrl(String url, Properties props) {
        return url + "?" + ("socketTimeout=" + getSocketTimeout() + "&connectTimeout=" + getConnectTimeout());
    }

    @Override
    public Dialect getDialect() {
        return DIALECT;
    }

    @Override
    public JsonArray getDatabasesAsJson() throws SQLException {
        JsonArray databases = executeAsJson("SELECT datname as name FROM pg_database;");
        for (int i = 0; i < databases.size(); i++) {
            databases.set(i, databases.get(i).getAsJsonObject().get("name"));
        }
        return databases;
    }

    @Override
    public long length() {
        JsonArray array = executeAsJson("SELECT pg_database_size(?)", getDatabase());
        if (array.size() > 0) {
            return array.get(0).getAsJsonObject().get("pg_database_size").getAsLong();
        }
        return -1;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    protected String queryToSqlString(String query, Statement statement, Object... param) {
        if (PreparedStatement.class.isInstance(statement)) {
            return statement.toString();
        }
        return super.queryToSqlString(query, statement, param);
    }

    @Override
    public Long getNextSequecialId(String table, String column) {
        JsonArray seqArray = executeAsJson("SELECT pg_get_serial_sequence(?, ?) AS seq", table, column);
        if (seqArray.size() == 0) {
            return null;
        }

        String sequence = seqArray.get(0).getAsJsonObject().get("seq").getAsString();

        JsonArray array = executeAsJson("SELECT last_value, is_called FROM " + sequence);
        if (array.size() == 0) {
            return null;
        }

        JsonObject obj = array.get(0).getAsJsonObject();
        long last = obj.get("last_value").getAsLong();
        boolean called = obj.get("is_called").getAsBoolean();

        return called ? last + 1 : last; // assumes increment_by = 1
    }

    /** Reads {@code format_type()} from {@code pg_attribute}, for example {@code character varying(80)}. */
    @Override
    protected java.util.Map<String, String> getDeclaredColumnTypes(String table) throws SQLException {
        try {
            JsonArray rows = tryExecuteAsJsonObject("SELECT a.attname AS name, format_type(a.atttypid, a.atttypmod) AS type"
                    + " FROM pg_attribute a WHERE a.attrelid = to_regclass(quote_ident(?)) AND a.attnum > 0"
                    + " AND NOT a.attisdropped", table).getAsJsonArray("body");
            java.util.Map<String, String> types = new java.util.HashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                JsonObject row = rows.get(i).getAsJsonObject();
                types.put(row.get("name").getAsString(), row.get("type").getAsString());
            }
            return types;
        } catch (SQLException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SQLException(ex);
        }
    }

    /** {@code setval} to {@code MAX(column) + 1} (not yet used), or nothing when the column has no sequence. */
    @Override
    public void syncSequence(String table, String column) throws SQLException {
        Dialect dialect = getDialect();
        String sql = "SELECT setval(seq, COALESCE((SELECT MAX(" + Dialect.quoteName(dialect, column) + ") FROM "
                + Dialect.quoteName(dialect, table) + "), 0) + 1, false) FROM (SELECT pg_get_serial_sequence("
                + dialect.stringLiteral(Dialect.quoteName(dialect, table)) + ", " + dialect.stringLiteral(column) + ") AS seq) s"
                + " WHERE seq IS NOT NULL";
        try {
            tryExecuteAsJson(sql);
        } catch (SQLException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SQLException(ex);
        }
    }

    @Override
    public Long getNextSequecialIdAndIncrement(String table, String column) {
        JsonArray array = executeAsJson("SELECT nextval(pg_get_serial_sequence(?, ?)) as \"value\"", table, column);
        if (array.size() > 0) {
            return array.get(0).getAsJsonObject().get("value").getAsLong();
        }
        return null;
    }

}
