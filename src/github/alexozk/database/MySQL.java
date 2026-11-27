package github.alexozk.database;

import com.google.gson.JsonObject;
import github.alexozk.database.dialect.MySQLDialect;
import github.alexozk.database.dialect.Dialect;
import java.sql.SQLException;

/**
 * MySQL connection ({@code jdbc:mysql://host:port/database}) using {@link MySQLDialect}.
 *
 * <p>Requires MySQL Connector/J on the classpath. Sequences are not supported.</p>
 *
 * @author alexozekoski
 */
public class MySQL extends Database {

    /** JDBC sub-protocol: {@value}. */
    public static final String JDBC = "mysql";

    /** Display name: {@value}. */
    public static final String NAME = "MySQL";

    /** Shared dialect instance. */
    public static final Dialect DIALECT = new MySQLDialect();

    /**
     * Creates a connection from a JSON configuration (see {@link Database#create(JsonObject)}).
     *
     * @param json the configuration
     */
    public MySQL(JsonObject json) {
        super(json);
        setJdbc(JDBC);
    }

    /**
     * Creates a connection.
     *
     * @param host the server host
     * @param port the server port, usually {@code 3306}
     * @param user the user name
     * @param password the password
     * @param database the database, or {@code null} to connect to the server only
     */
    public MySQL(String host, Integer port, String user, String password, String database) {
        super(JDBC, host, port, user, password, database);
    }

    /** Creates an unconfigured connection. */
    public MySQL() {
        setJdbc(JDBC);
    }

    @Override
    public Dialect getDialect() {
        return DIALECT;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public Long getNextSequecialId(String table, String column) {
        throw new UnsupportedOperationException("Not supported yet."); // Generated from nbfs://nbhost/SystemFileSystem/Templates/Classes/Code/GeneratedMethodBody
    }

    @Override
    public long length() {
        throw new UnsupportedOperationException("Not supported yet."); // Generated from nbfs://nbhost/SystemFileSystem/Templates/Classes/Code/GeneratedMethodBody
    }

    /** Reads {@code COLUMN_TYPE} from {@code information_schema.COLUMNS}, for example {@code varchar(80)}. */
    @Override
    protected java.util.Map<String, String> getDeclaredColumnTypes(String table) throws SQLException {
        try {
            com.google.gson.JsonArray rows = tryExecuteAsJsonObject("SELECT COLUMN_NAME AS name, COLUMN_TYPE AS type"
                    + " FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?", table)
                    .getAsJsonArray("body");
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

    @Override
    public Long getNextSequecialIdAndIncrement(String table, String column) {
        throw new UnsupportedOperationException("Not supported yet."); // Generated from nbfs://nbhost/SystemFileSystem/Templates/Classes/Code/GeneratedMethodBody
    }
}
