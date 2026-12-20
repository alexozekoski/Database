package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import github.alexozk.database.model.Model;
import github.alexozk.database.migration.Table;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import github.alexozk.database.dialect.Dialect;
import github.alexozk.database.model.ModelUtil;
import github.alexozk.database.model.cast.CastUtil;
import github.alexozk.database.query.Query;
import github.alexozk.database.query.QueryModel;
import java.io.File;
import java.io.IOException;
import java.sql.DatabaseMetaData;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Base class of every connection: one JDBC {@link Connection} plus the helpers built on top of it.
 *
 * <p>Concrete subclasses ({@link PostgreSQL}, {@link MySQL}, {@link SQLite}) provide the JDBC URL and the
 * {@link Dialect}. The API comes in two flavours:</p>
 * <ul>
 * <li>{@code tryXxx(...)} methods throw the underlying {@link SQLException};</li>
 * <li>{@code xxx(...)} methods never throw: they return {@code false}, {@code null} or {@code -1} and report the
 * error through {@link LogDatabase}.</li>
 * </ul>
 * <p>Connections are opened with auto-commit disabled. Outside {@link #executeTransaction(DatabaseTransaction)}
 * every statement is committed on its own; when a statement fails because the connection was lost, it is retried
 * after reconnecting (see {@link #setAutoreconnect(boolean)} and {@link #setMaxReconnectAttempts(int)}).</p>
 * <p>An instance is <b>not</b> thread-safe; wrap it in {@link SynchronizedDatabase} to share it between threads.</p>
 *
 * <pre>{@code
 * SQLite db = new SQLite("data/app.db");
 * db.tryConnect();
 * try {
 *     db.tryExecuteUpdate("INSERT INTO users (name) VALUES (?)", "Ana");
 *     JsonArray rows = db.executeAsJson("SELECT * FROM users WHERE name = ?", "Ana");
 * } finally {
 *     db.tryDisconnect();
 * }
 * }</pre>
 *
 * @author alexozekoski
 */
public abstract class Database {

    /** The JDBC connection, or {@code null} before connecting. */
    private Connection con;
    /** JDBC driver class name. */
    private String jdbc;
    /** Server host name. */
    private String host;
    /** User name. */
    private String user;
    /** Password. */
    private String password;
    /** Database name (the file path for SQLite). */
    private String database;
    /** Server port, or {@code null} for the driver default. */
    private Integer port;
    /** Name the connection reports to the server, when the driver supports it. */
    private String applicationName;
    /** Seconds to wait when opening the connection. */
    private int connectTimeout = 30;
    /** Seconds a read on the connection may block. */
    private int socketTimeout = 60;
    /** Seconds to wait for the login. */
    private int loginTimeout = 30;
    /** How many times a statement is retried after reconnecting. */
    private int maxReconnectAttempts = 10;

    /** Extra connection properties passed to the driver. */
    private Properties props;

    /**
     * When {@code true}, every connection prints the SQL it executes to {@code System.out}, as if
     * {@link #setDebugger(boolean)} had been enabled on all of them.
     */
    public static boolean FORCE_DEBUGGER = false;

    /**
     * Global hook that receives every SQL statement executed by any connection, or {@code null} for none.
     */
    public static DatabaseListener DEFAULT_LISTENER = null;

    /**
     * Every database whose connection is open: a database enters when {@code tryConnect} (or {@code connect})
     * succeeds and leaves when it is disconnected, or when a new connection attempt fails. A
     * {@link SynchronizedDatabase} is listed instead of the database it wraps.
     *
     * <p>The list is synchronized; iterate it inside {@code synchronized (Database.CONNECTIONS)}. A connection the
     * server closed stays listed until {@code tryDisconnect} or the next connection attempt.</p>
     */
    public static final List<Database> CONNECTIONS = java.util.Collections.synchronizedList(new ArrayList<>());

    /**
     * Adds a database to {@link #CONNECTIONS}, once.
     *
     * @param database the database whose connection opened
     */
    static void track(Database database) {
        synchronized (CONNECTIONS) {
            if (!CONNECTIONS.contains(database.listedAs)) {
                CONNECTIONS.add(database.listedAs);
            }
        }
    }

    /**
     * Removes a database from {@link #CONNECTIONS}.
     *
     * @param database the database whose connection closed
     */
    static void untrack(Database database) {
        CONNECTIONS.remove(database.listedAs);
    }

    /**
     * The object that stands for this database in {@link #CONNECTIONS}: itself, or the {@link SynchronizedDatabase}
     * that wraps it, so reconnections made inside the wrapper keep listing the wrapper.
     */
    Database listedAs = this;

    /** Whether the SQL that runs is printed. */
    private boolean debugger = false;

    /** Whether a lost connection is opened again and the statement retried. */
    private volatile boolean autoReconnect = true;

    /**
     * Set by {@link #tryDisconnect()} and cleared by {@link #tryConnect(boolean, Properties)}: a connection closed on
     * purpose is never opened again automatically, only by connecting again.
     */
    private volatile boolean disconnectedOnPurpose = false;

    /** Automatic reconnections that opened the connection again, since the last explicit connect or reset. */
    private final AtomicLong autoReconnects = new AtomicLong();

    /** Automatic reconnections tried (opened or failed), since the last explicit connect or reset. */
    private final AtomicLong autoReconnectAttempts = new AtomicLong();

    /**
     * The thread reopening the connection in {@link #reconnect(boolean)}, so that
     * {@link #tryConnect(boolean, Properties)} can tell a reconnection from an explicit connect.
     */
    private volatile Thread reconnecting;

    /**
     * Whether the connection was opened (or last set) read-only, so that an automatic reconnection opens it the same
     * way.
     */
    private volatile boolean openedReadOnly;

    /** Auto-commit mode restored after each statement or transaction. */
    private volatile boolean autoCommit = true;

//    static {
//        try {
//            Class.forName("org.postgresql.Driver");
//            Class.forName("com.mysql.jdbc.Driver");
//            Class.forName("org.sqlite.JDBC");
//        } catch (ClassNotFoundException ex) {
//            Log.printError(ex);
//        }
//    }

    /**
     * Creates a disconnected database for the given JDBC sub-protocol.
     *
     * @param jdbc the JDBC name: {@link PostgreSQL#JDBC}, {@link MySQL#JDBC} or {@link SQLite#JDBC}
     * @param host the server host, for example {@code localhost} ({@code null} for SQLite)
     * @param port the server port, for example {@code 5432} ({@code null} for SQLite)
     * @param user the user name
     * @param password the password
     * @param database the database (schema) name, or the file path for SQLite
     * @return a new instance, or {@code null} when {@code jdbc} is not supported
     */
    public static Database create(String jdbc, String host, Integer port, String user, String password, String database) {
        switch (jdbc) {
            case PostgreSQL.JDBC: {
                return new PostgreSQL(host, port, user, password, database);
            }
            case MySQL.JDBC: {
                return new MySQL(host, port, user, password, database);
            }
            case SQLite.JDBC: {
                return new SQLite(host, port, user, password, database);
            }
        }
        return null;
    }

    /**
     * Creates a disconnected database from a JSON configuration.
     *
     * <p>Keys: {@code jdbc} (required), {@code host}, {@code port}, {@code user}, {@code password}, {@code database}
     * and the optional {@code connect_timeout}, {@code login_timeout}, {@code socket_timeout}, {@code application_name}
     * and {@code debugger}.</p>
     *
     * @param json the configuration
     * @return a new instance, or {@code null} when {@code jdbc} is not supported
     */
    public static Database create(JsonObject json) {
        switch (json.get("jdbc").getAsString()) {
            case PostgreSQL.JDBC: {
                return new PostgreSQL(json);
            }
            case MySQL.JDBC: {
                return new MySQL(json);
            }
            case SQLite.JDBC: {
                return new SQLite(json);
            }
        }
        return null;
    }

    /**
     * Formats a statement for logging: the SQL text followed by each parameter and its type.
     *
     * @param query the SQL text
     * @param statement the JDBC statement that runs it
     * @param param the bound parameters
     * @return the text sent to {@link #DEFAULT_LISTENER} and to the debugger output
     */
    protected String queryToSqlString(String query, Statement statement, Object... param) {
        StringBuilder value = new StringBuilder(query);
        for (Object param1 : param) {
            value.append('\t').append(param1);
            if (param1 != null) {
                value.append(' ').append(param1.getClass());
            }
        }
        return value.toString();
    }

    /**
     * Text of a column value in JSON results: binary values ({@code BLOB}, {@code BYTEA}) become Base64.
     *
     * @param value a non-null value read with {@code getObject}
     * @return the text
     * @throws SQLException if a {@link java.sql.Blob} cannot be read
     */
    protected static String textValue(Object value) throws SQLException {
        if (value instanceof byte[]) {
            return java.util.Base64.getEncoder().encodeToString((byte[]) value);
        }
        if (value instanceof java.sql.Blob) {
            java.sql.Blob blob = (java.sql.Blob) value;
            return java.util.Base64.getEncoder().encodeToString(blob.getBytes(1, (int) blob.length()));
        }
        return value.toString();
    }

    /**
     * Closes a statement, ignoring errors.
     *
     * @param statement the statement, or {@code null}
     */
    private static void closeQuietly(Statement statement) {
        try {
            if (statement != null && !statement.isClosed()) {
                statement.close();
            }
        } catch (SQLException ignored) {
            // the statement is unusable anyway
        }
    }

    /**
     * Converts a parameter into a value every JDBC driver accepts: enums are bound by {@code name()} (the way models
     * store them) and a plain {@link java.util.Date} as a {@link java.sql.Timestamp}.
     *
     * @param value the parameter
     * @return the value to bind
     */
    protected Object toJdbcValue(Object value) {
        if (value instanceof Enum) {
            return ((Enum<?>) value).name();
        }
        if (value instanceof java.util.Date && !(value instanceof java.sql.Date) && !(value instanceof java.sql.Time)
                && !(value instanceof java.sql.Timestamp)) {
            return new java.sql.Timestamp(((java.util.Date) value).getTime());
        }
        return value;
    }

    /**
     * Prepares a statement and binds its parameters.
     *
     * @param query the SQL with {@code ?} placeholders
     * @param returnKeys whether generated keys are requested
     * @param param the values to bind
     * @return the statement
     * @throws SQLException if the statement cannot be prepared
     */
    private PreparedStatement createPreparedStatement(String query, boolean returnKeys, Object... param) throws SQLException {
        PreparedStatement stmt;
        if (returnKeys) {
            stmt = con.prepareStatement(query, Statement.RETURN_GENERATED_KEYS);
        } else {
            stmt = con.prepareStatement(query);
        }
        try {
            stmt.closeOnCompletion();
            if (param != null) {
                for (int i = 0; i < param.length; i++) {
                    stmt.setObject(i + 1, toJdbcValue(param[i]));
                }
            }
        } catch (SQLException | RuntimeException ex) {
            closeQuietly(stmt);
            throw ex;
        }
        printQuery(query, stmt, param == null ? new Object[0] : param);
        return stmt;
    }

    /**
     * Reports a statement to {@link #DEFAULT_LISTENER} and, when debugging is enabled, prints it. The text is only
     * built when one of them will read it.
     *
     * @param query the SQL text
     * @param statement the JDBC statement that runs it
     * @param param the bound parameters
     */
    public void printQuery(String query, Statement statement, Object... param) {
        DatabaseListener listener = DEFAULT_LISTENER;
        boolean print = debugger || FORCE_DEBUGGER;
        if (listener == null && !print) {
            return;
        }
        String value = queryToSqlString(query, statement, param);
        if (listener != null) {
            listener.query(value, this);
        }
        if (print) {
            System.out.println(value);
        }
    }

    /**
     * Reports a statement without parameters to {@link #DEFAULT_LISTENER} and, when debugging is enabled, prints it.
     * The text is only built when one of them will read it.
     *
     * @param query the SQL text
     * @param statement the JDBC statement that runs it
     */
    public void printQuery(String query, Statement statement) {
        DatabaseListener listener = DEFAULT_LISTENER;
        boolean print = debugger || FORCE_DEBUGGER;
        if (listener == null && !print) {
            return;
        }
        String value = queryToSqlString(query, statement);
        if (listener != null) {
            listener.query(value, this);
        }
        if (print) {
            System.out.println(value);
        }
    }

    /**
     * Creates a statement that closes when its result is closed.
     *
     * @return the statement
     * @throws SQLException if it cannot be created
     */
    private Statement createStatement() throws SQLException {
        Statement st = con.createStatement();
        st.closeOnCompletion();
        return st;
    }

    /**
     * Returns the underlying JDBC connection.
     *
     * @return the connection, or {@code null} before the first connect
     */
    public Connection getJdbcConnection() {
        return con;
    }

    /**
     * Creates a database configured from JSON (see {@link #setJsonConfig(JsonObject)}).
     *
     * @param json the configuration
     */
    protected Database(JsonObject json) {
        setJsonConfig(json);
    }

    /**
     * Creates a database with explicit connection settings.
     *
     * @param jdbc the JDBC sub-protocol, for example {@code postgresql}
     * @param host the server host, or {@code null}
     * @param port the server port, or {@code null}
     * @param user the user name, or {@code null}
     * @param password the password, or {@code null}
     * @param database the database name or file path, or {@code null}
     */
    protected Database(String jdbc, String host, Integer port, String user, String password, String database) {
        this.jdbc = jdbc;
        this.host = host;
        this.user = user;
        this.password = password;
        this.database = database;
        this.port = port;
    }

    /**
     * Creates an unconfigured database. Subclasses or {@link #setJsonConfig(JsonObject)} must supply the settings
     * before connecting.
     */
    public Database() {
    }

    /**
     * Applies a JSON configuration (same keys as {@link #create(JsonObject)}).
     *
     * @param json the configuration; {@code jdbc} is required
     */
    public void setJsonConfig(JsonObject json) {
        this.jdbc = json.get("jdbc").getAsString();
        this.host = getAsString(json.get("host"));
        this.user = getAsString(json.get("user"));
        this.password = getAsString(json.get("password"));
        this.database = getAsString(json.get("database"));
        this.port = getAsInt(json.get("port"));
        if (json.has("connect_timeout")) {
            this.connectTimeout = getAsInt(json.get("connect_timeout"));
        }
        if (json.has("login_timeout")) {
            this.loginTimeout = getAsInt(json.get("login_timeout"));
        }
        if (json.has("socket_timeout")) {
            this.socketTimeout = getAsInt(json.get("socket_timeout"));
        }
        if (json.has("application_name")) {
            this.applicationName = getAsString(json.get("application_name"));
        }
        if (json.has("debugger")) {
            setDebugger(json.get("debugger").getAsBoolean());
        }
    }

    /**
     * Reads a JSON text of the configuration.
     *
     * @param json the value, or {@code null}
     * @return the text, or {@code null} when absent
     */
    private String getAsString(JsonElement json) {
        if (json == null || json.isJsonNull()) {
            return null;
        } else {
            return json.getAsString();
        }
    }

    /**
     * Reads a JSON number of the configuration.
     *
     * @param json the value, or {@code null}
     * @return the number, or {@code null} when absent
     */
    private Integer getAsInt(JsonElement json) {
        if (json == null || json.isJsonNull()) {
            return null;
        } else {
            return json.getAsInt();
        }
    }

    /**
     * Returns the JDBC sub-protocol of this connection, for example {@code postgresql}.
     *
     * @return the JDBC name
     */
    public String getJdbc() {
        return jdbc;
    }

    /**
     * Sets the JDBC sub-protocol.
     *
     * @param jdbc the JDBC name
     */
    protected void setJdbc(String jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Returns the server host.
     *
     * @return the host, or {@code null}
     */
    public String getHost() {
        return host;
    }

    /**
     * Returns the user name.
     *
     * @return the user, or {@code null}
     */
    public String getUser() {
        return user;
    }

    /**
     * Returns the password.
     *
     * @return the password, or {@code null}
     */
    public String getPassword() {
        return password;
    }

    /**
     * Returns the database name (or the file path for SQLite).
     *
     * @return the database, or {@code null}
     */
    public String getDatabase() {
        return database;
    }

    /**
     * Returns the server port.
     *
     * @return the port, or {@code null}
     */
    public Integer getPort() {
        return port;
    }

    /**
     * Runs a query and returns its rows as JSON objects, without throwing.
     *
     * <p><b>The SQL is executed as given:</b> never concatenate user input into it, use
     * {@link #executeAsJson(String, Object...)} instead.</p>
     *
     * @param query the SQL query
     * @return one JSON object per row, or {@code null} on error
     */
    public JsonArray executeAsJson(String query) {
        try {
            return tryExecuteAsJson(query);
        } catch (SQLException | RuntimeException ex) {
            LogDatabase.printError(ex);
            return null;
        }
    }

    /**
     * Runs a query and returns its rows as JSON objects.
     *
     * <p><b>The SQL is executed as given:</b> never concatenate user input into it.</p>
     *
     * @param query the SQL query
     * @return one JSON object per row
     * @throws SQLException if the query fails (other failures are wrapped in an {@code SQLException})
     */
    public JsonArray tryExecuteAsJson(String query) throws SQLException {
        try {
            return tryExecuteAsJsonObject(query).getAsJsonArray("body");
        } catch (SQLException | RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SQLException(ex);
        }
    }

    /**
     * Returns whether the JDBC connection is open.
     *
     * @return {@code true} while connected
     */
    public boolean isConnected() {
        try {
            return con != null && !con.isClosed();
        } catch (SQLException ex) {
            LogDatabase.printError(ex);
            return false;
        }
    }

    /**
     * Reopens a connection that was opened before and has been lost, with the same properties.
     *
     * <p>A connection closed with {@link #disconnect()} or {@link #tryDisconnect()} is not reopened here (nor by the
     * automatic reconnection): only {@link #connect()} or {@link #tryConnect()} opens it again.</p>
     *
     * @return {@code true} when a reconnection was made; {@code false} when already connected, never connected or
     * closed with {@code disconnect()}
     * @throws SQLException if the connection cannot be opened
     */
    public boolean tryReconnect() throws SQLException {
        return reconnect(false);
    }

    /**
     * Reopens a lost connection with the same properties; see {@link #tryReconnect()}.
     *
     * @param automatic {@code true} when a statement or a transaction reconnects on its own: the attempt and, when it
     * opens the connection, the reconnection are counted ({@link #getAutoReconnectAttempts()},
     * {@link #getAutoReconnectCount()}); {@code false} for {@link #tryReconnect()}, which counts nothing
     * @return {@code true} when the connection was opened again
     * @throws SQLException if the connection cannot be opened
     */
    private boolean reconnect(boolean automatic) throws SQLException {
        if (isConnected() || con == null || disconnectedOnPurpose) {
            return false;
        }
        if (automatic) {
            autoReconnectAttempts.incrementAndGet();
        }
        Thread previous = reconnecting;
        reconnecting = Thread.currentThread();
        try {
            tryConnect(openedReadOnly, props); // same mode as before: a read-only connection stays read-only
        } finally {
            reconnecting = previous;
        }
        if (automatic) {
            autoReconnects.incrementAndGet();
        }
        return true;
    }

    /**
     * Returns how many times the connection was opened again automatically (a statement or a transaction that found
     * it lost) since the last explicit {@link #connect()} / {@link #tryConnect()} or
     * {@link #resetAutoReconnectCounters()}. {@link #tryReconnect()} called by hand is not counted.
     *
     * @return the successful automatic reconnections
     */
    public long getAutoReconnectCount() {
        return autoReconnects.get();
    }

    /**
     * Returns how many automatic reconnections were tried, the ones that opened the connection and the ones that
     * failed, since the last explicit {@link #connect()} / {@link #tryConnect()} or
     * {@link #resetAutoReconnectCounters()}. Attempts minus {@link #getAutoReconnectCount()} is how many failed.
     *
     * @return the automatic reconnection attempts
     */
    public long getAutoReconnectAttempts() {
        return autoReconnectAttempts.get();
    }

    /**
     * Sets {@link #getAutoReconnectCount()} and {@link #getAutoReconnectAttempts()} back to zero. An explicit
     * {@link #connect()} / {@link #tryConnect()} does the same.
     */
    public void resetAutoReconnectCounters() {
        autoReconnects.set(0);
        autoReconnectAttempts.set(0);
    }

    /**
     * Returns whether the connection was closed with {@link #disconnect()} or {@link #tryDisconnect()} and not opened
     * again since. Such a connection is never reopened automatically; statements on it fail until
     * {@link #connect()} is called.
     *
     * @return {@code true} after {@code disconnect()}, until the next {@code connect()}
     */
    public boolean isDisconnectedOnPurpose() {
        return disconnectedOnPurpose;
    }

    /**
     * Builds the error of a statement run after {@link #disconnect()}.
     *
     * @param cause the driver's error, or {@code null}
     * @return the error, with SQL state {@code 08003} (connection does not exist)
     */
    private SQLException disconnectedError(SQLException cause) {
        return new SQLException("The connection was closed with disconnect() (or released to its pool) and is not"
                + " reopened automatically; call connect() to open it again", "08003", cause);
    }

    /**
     * Opens a read/write connection.
     *
     * @throws SQLException if the connection cannot be opened
     */
    public void tryConnect() throws SQLException {
        tryConnect(false);
    }

    /**
     * Opens a read/write connection with extra JDBC properties.
     *
     * @param props driver properties, or {@code null}
     * @throws SQLException if the connection cannot be opened
     */
    public void tryConnect(Properties props) throws SQLException {
        tryConnect(false, props);
    }

    /**
     * Opens a connection.
     *
     * @param readOnly {@code true} for a read-only connection
     * @throws SQLException if the connection cannot be opened
     */
    public void tryConnect(boolean readOnly) throws SQLException {
        tryConnect(readOnly, null);
    }

    /**
     * Opens a connection, closing the previous one if it is still open.
     *
     * <p>The URL is {@code jdbc:<jdbc>://<host>:<port>/<database>}; missing parts are skipped. {@code user} and
     * {@code password} are added to {@code props} unless already present. The connection is created with auto-commit
     * disabled.</p>
     *
     * @param readOnly {@code true} for a read-only connection
     * @param props driver properties, or {@code null}
     * @throws SQLException if the connection cannot be opened
     */
    public void tryConnect(boolean readOnly, Properties props) throws SQLException {
        if (reconnecting != Thread.currentThread()) {
            resetAutoReconnectCounters(); // an explicit connect starts the counts again; a reconnection does not
        }
        this.props = props;
        String url = "jdbc:" + jdbc + ":";

        // host and database end up inside the URL: checked and encoded so that '?', '&', '/' or '#' in them cannot add
        // driver properties or point to another server or database (JDBC URL injection)
        boolean hasHost = host != null && !host.isEmpty();
        if (hasHost) {
            url += "//" + urlHost(host);
        }
        if (port != null) {
            url += ":" + port + "/";
        } else if (hasHost) {
            url += "/";
        }
        if (database != null && !database.isEmpty()) {
            url += urlDatabase(database);
        }
        openedReadOnly = readOnly;
        disconnectedOnPurpose = false; // connecting by hand allows the automatic reconnection again
        if (con != null && !con.isClosed()) {
            con.close();
        }

        if (props == null) {
            props = new Properties();
        }
        Connection opened = null;
        try {
            url = getConnectUrl(url, props);
            getConnectProps(url, props);
            opened = tryConnectWithProps(url, props);
            opened.setReadOnly(readOnly);
            opened.setAutoCommit(false);
        } catch (SQLException | RuntimeException failed) {
            if (opened != null) {
                // opened but not usable: close it, or it would stay open on the server with nobody to close it
                try {
                    opened.close();
                } catch (SQLException closing) {
                    failed.addSuppressed(closing);
                }
            }
            untrack(this);
            throw failed;
        }
        con = opened;
        track(this);
    }

    /**
     * Opens the JDBC connection; adds the configured user and password to {@code props}.
     *
     * @param url the JDBC URL
     * @param props driver properties (never {@code null})
     * @return the new connection
     * @throws SQLException if the driver cannot connect
     */
    protected Connection tryConnectWithProps(String url, Properties props) throws SQLException {
        if (!props.containsKey("user") && user != null) {
            props.put("user", user);
        }
        if (!props.containsKey("password") && password != null) {
            props.put("password", password);
        }
        return DriverManager.getConnection(url, props);
    }

    /** One server of the host setting: a name, an IPv4 address or an IPv6 address in brackets, with an optional port. */
    private static final java.util.regex.Pattern HOST = java.util.regex.Pattern.compile(
            "(?:\\[[0-9A-Fa-f:.]+\\]|[A-Za-z0-9._-]+)(?::[0-9]{1,5})?");

    /**
     * Checks the host setting before it is written into the JDBC URL: one server or a comma-separated list, each a
     * host name, an IPv4 address or an IPv6 address in brackets, with an optional {@code :port}.
     *
     * @param host the host setting
     * @return the host, unchanged
     * @throws SQLException (SQL state {@code 08001}) when it contains anything else, such as {@code /}, {@code ?},
     * {@code &}, {@code #}, {@code @} or spaces, which would change the URL
     */
    protected String urlHost(String host) throws SQLException {
        for (String part : host.split(",", -1)) {
            if (!HOST.matcher(part).matches()) {
                throw new SQLException("Invalid host \"" + host + "\": only host names, IP addresses and :port are"
                        + " accepted", "08001");
            }
        }
        return host;
    }

    /**
     * Writes the database name into the JDBC URL. Every character but letters, digits, {@code -}, {@code _},
     * {@code .} and {@code ~} is percent-encoded (the PostgreSQL and MySQL drivers decode it back), so a name containing
     * {@code ?}, {@code &}, {@code /} or {@code #} names that database instead of adding driver properties.
     *
     * @param database the database name
     * @return the encoded name
     * @throws SQLException when the name cannot be written (subclasses)
     */
    protected String urlDatabase(String database) throws SQLException {
        StringBuilder out = new StringBuilder();
        for (byte b : database.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xff);
            if (c < 128 && (Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.' || c == '~')) {
                out.append(c);
            } else {
                out.append('%').append(Character.toUpperCase(Character.forDigit((b >> 4) & 0xf, 16)))
                        .append(Character.toUpperCase(Character.forDigit(b & 0xf, 16)));
            }
        }
        return out.toString();
    }

    /**
     * Hook for subclasses to adjust the JDBC URL before connecting.
     *
     * @param url the URL built from host, port and database
     * @param props driver properties
     * @return the URL to use
     */
    protected String getConnectUrl(String url, Properties props) {
        return url;
    }

    /**
     * Hook for subclasses to add driver properties (timeouts, application name...) before connecting.
     *
     * @param url the JDBC URL
     * @param props driver properties to complete
     */
    protected void getConnectProps(String url, Properties props) {

    }

    /**
     * Connects to the configured database, creating it first when it does not exist (PostgreSQL/MySQL).
     *
     * @throws SQLException if the server cannot be reached or the database cannot be created
     * @throws Exception on any other failure
     */
    public void tryConnectOrCreateDatabase() throws SQLException, Exception {
        try {
            tryConnect();
        } catch (Exception ex) {
            String database = getDatabase();
            if (database == null) {
                throw ex;
            }
            this.database = null;
            tryConnect();
            tryCreateDatabase(database);
            tryDisconnect();
            this.database = database;
            tryConnect();
        }
    }

    /**
     * Same as {@link #tryConnectOrCreateDatabase()} without throwing.
     *
     * @return {@code true} when connected
     */
    public boolean connectOrCreateDatabase() {
        try {
            tryConnectOrCreateDatabase();
            return true;
        } catch (Exception ex) {
            LogDatabase.printError(ex);
        }
        return false;
    }

    /**
     * Opens a connection without throwing.
     *
     * @param readOnly {@code true} for a read-only connection
     * @return {@code false} when the connection failed
     */
    public boolean connect(boolean readOnly) {
        try {
            tryConnect(readOnly);
        } catch (SQLException e) {
            LogDatabase.printError(e);
            return false;
        }
        return true;
    }

    /**
     * Opens a connection without throwing.
     *
     * @param readOnly {@code true} for a read-only connection
     * @param props driver properties, or {@code null}
     * @return {@code false} when the connection failed
     */
    public boolean connect(boolean readOnly, Properties props) {
        try {
            tryConnect(readOnly, props);
        } catch (SQLException e) {
            LogDatabase.printError(e);
            return false;
        }
        return true;
    }

    /**
     * Opens a read/write connection without throwing.
     *
     * @param props driver properties, or {@code null}
     * @return {@code false} when the connection failed
     */
    public boolean connect(Properties props) {
        try {
            tryConnect(props);
        } catch (SQLException e) {
            LogDatabase.printError(e);
            return false;
        }
        return true;
    }

    /**
     * Opens a read/write connection without throwing.
     *
     * @return {@code false} when the connection failed
     */
    public boolean connect() {
        try {
            tryConnect();
        } catch (SQLException e) {
            LogDatabase.printError(e);
            return false;
        }
        return true;
    }

    /**
     * Closes the connection. From now on the connection is not reopened automatically: statements fail with an
     * {@link SQLException} (SQL state {@code 08003}) until {@link #connect()} or {@link #tryConnect()} is called. A
     * {@link PoolDynamicDatabase} disconnects the connections it releases, so a released connection that is still used
     * fails instead of silently opening a connection that nobody would close.
     *
     * @throws SQLException if the driver fails to close it
     */
    public void tryDisconnect() throws SQLException {
        disconnectedOnPurpose = true; // before closing, so a statement running right now cannot reopen it
        try {
            if (con != null) {
                con.close();
            }
        } finally {
            untrack(this);
        }
    }

    /**
     * Closes the connection without throwing.
     *
     * @return {@code false} when closing failed
     */
    public boolean disconnect() {
        try {
            tryDisconnect();
        } catch (SQLException ex) {
            LogDatabase.printError(ex);
            return false;
        }
        return true;
    }

    /**
     * Runs a query and returns {@code {"head": [labels], "body": [rows]}}, without throwing.
     *
     * <p><b>The SQL is executed as given:</b> never concatenate user input into it.</p>
     *
     * @param query the SQL query
     * @return the result, or {@code null} on error
     */
    public JsonObject executeAsJsonObject(String query) {
        try {
            return tryExecuteAsJsonObject(query);
        } catch (Exception e) {
            LogDatabase.printError(e);
            return null;
        }
    }

    /**
     * Runs a query and returns {@code {"head": [labels], "body": [rows]}}.
     *
     * <p>Numbers and booleans become JSON primitives, dates are formatted by {@link CastUtil#toJson(java.util.Date)},
     * {@code NULL} becomes {@code JsonNull} and everything else its string form. <b>The SQL is executed as given.</b></p>
     *
     * @param query the SQL query
     * @return the column labels and the rows
     * @throws SQLException if the query fails
     * @throws Exception on any other failure
     */
    public JsonObject tryExecuteAsJsonObject(String query) throws SQLException, Exception {
        JsonArray json = new JsonArray();
        JsonArray head = new JsonArray();
        tryExecute((resultSet) -> {
            if (resultSet != null) {
                try {
                    ResultSetMetaData resultSetMetaData = resultSet.getMetaData();
                    for (int col = 1; col <= resultSetMetaData.getColumnCount(); col++) {
                        head.add(resultSetMetaData.getColumnLabel(col));

                    }
                    while (resultSet.next()) {
                        JsonObject linha = new JsonObject();

                        for (int col = 1; col <= resultSetMetaData.getColumnCount(); col++) {
                            Object value = resultSet.getObject(col);
                            if (value == null) {
                                linha.add(resultSetMetaData.getColumnLabel(col), JsonNull.INSTANCE);
                            } else if (Number.class.isInstance(value)) {
                                linha.addProperty(resultSetMetaData.getColumnLabel(col), (Number) value);
                            } else if (Boolean.class.isInstance(value)) {
                                linha.addProperty(resultSetMetaData.getColumnLabel(col), (Boolean) value);
                            } else if (Date.class.isInstance(value)) {
                                linha.add(resultSetMetaData.getColumnLabel(col), CastUtil.toJson((Date) value));
                            } else {
                                linha.addProperty(resultSetMetaData.getColumnLabel(col), textValue(value));
                            }
                        }
                        json.add(linha);
                    }
                } catch (SQLException e) {
                    throw e;
                }
            }
        }, query);

        JsonObject ob = new JsonObject();
        ob.add("head", head);
        ob.add("body", json);
        return ob;
    }

    /**
     * Runs a parameterized query and returns its rows as JSON objects, without throwing.
     *
     * @param query the SQL query with {@code ?} placeholders
     * @param objects the values bound to the placeholders
     * @return one JSON object per row, or {@code null} on error
     */
    public JsonArray executeAsJson(String query, Object... objects) {
        JsonObject ob = executeAsJsonObject(query, objects);
        return ob != null ? ob.get("body").getAsJsonArray() : null;
    }

    /**
     * Runs a parameterized query and returns {@code {"head": [...], "body": [...]}}, without throwing.
     *
     * @param query the SQL query with {@code ?} placeholders
     * @param objects the values bound to the placeholders
     * @return the result, or {@code null} on error
     */
    public JsonObject executeAsJsonObject(String query, Object... objects) {
        try {
            return tryExecuteAsJsonObject(query, objects);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return null;
        }

    }

    /**
     * Runs a parameterized query and returns {@code {"head": [labels], "body": [rows]}}.
     *
     * @param query the SQL query with {@code ?} placeholders
     * @param objects the values bound to the placeholders (String, numbers, dates, byte[]...)
     * @return the column labels and the rows
     * @throws SQLException if the query fails
     * @throws Exception on any other failure
     */
    public JsonObject tryExecuteAsJsonObject(String query, Object... objects) throws SQLException, Exception {
        JsonArray json = new JsonArray();
        JsonArray head = new JsonArray();
        tryExecute((resultSet) -> {
            if (resultSet != null) {
                try {
                    ResultSetMetaData resultSetMetaData = resultSet.getMetaData();
                    for (int col = 1; col <= resultSetMetaData.getColumnCount(); col++) {
                        head.add(resultSetMetaData.getColumnLabel(col));
                    }
                    while (resultSet.next()) {
                        JsonObject linha = new JsonObject();

                        for (int col = 1; col <= resultSetMetaData.getColumnCount(); col++) {
                            Object value = resultSet.getObject(col);
                            if (value == null) {
                                linha.add(resultSetMetaData.getColumnLabel(col), JsonNull.INSTANCE);
                            } else if (Number.class.isInstance(value)) {
                                linha.addProperty(resultSetMetaData.getColumnLabel(col), (Number) value);
                            } else if (Boolean.class.isInstance(value)) {
                                linha.addProperty(resultSetMetaData.getColumnLabel(col), (Boolean) value);
                            } else if (Date.class.isInstance(value)) {
                                linha.add(resultSetMetaData.getColumnLabel(col), CastUtil.toJson((Date) value));
                            } else {
                                linha.addProperty(resultSetMetaData.getColumnLabel(col), textValue(value));
                            }

                        }
                        json.add(linha);
                    }
                } catch (SQLException e) {
                    throw e;
                }
            }
        }, query, objects);

        JsonObject ob = new JsonObject();
        ob.add("head", head);
        ob.add("body", json);
        return ob;
    }

    /**
     * Runs a transaction without throwing; a failure is rolled back and passed to the callback.
     *
     * @param databaseTransaction the work to run
     * @param errorCallback receives the error, or {@code null} to only log it
     */
    public void executeTransaction(DatabaseTransaction databaseTransaction, DatabaseException errorCallback) {
        try {
            executeTransaction(databaseTransaction);
        } catch (Exception ex) {
            if (errorCallback != null) {
                errorCallback.run(ex);
            } else {
                LogDatabase.printError(ex);
            }
        }
    }

    /**
     * Runs a block of work in one transaction.
     *
     * <p>Everything is committed when the block returns and rolled back when it throws; the original exception is
     * rethrown. Nested calls (including model operations such as {@code insert}) join the outer transaction.</p>
     *
     * <pre>{@code
     * db.executeTransaction(tx -> {
     *     tx.tryExecuteUpdate("UPDATE accounts SET balance = balance - ? WHERE id = ?", 30, 1);
     *     tx.tryExecuteUpdate("UPDATE accounts SET balance = balance + ? WHERE id = ?", 30, 2);
     * });
     * }</pre>
     *
     * @param databaseTransaction the work to run; it receives this database
     * @throws Exception the exception thrown by the block, after the rollback
     */
    public void executeTransaction(DatabaseTransaction databaseTransaction) throws Exception {
        if (!autoCommit) {
            // Already inside a transaction: join it so the outer block decides commit/rollback.
            databaseTransaction.run(this);
            return;
        }
        try {
            Savepoint sp = beginTransaction();
            autoCommit = false;
            try {
                databaseTransaction.run(this);
            } catch (Exception ex) {
                rollback(sp);
                throw ex;
            }
            autoCommit = true;
            commit(sp);
        } finally {
            autoCommit = true;
        }
    }

    /**
     * Called when a statement failed: returns normally when the connection was lost and has been opened again, so the
     * statement may run once more; rethrows the error otherwise.
     *
     * <p>A connection closed with {@link #disconnect()} is never reopened here: the error says to call
     * {@link #connect()}.</p>
     *
     * <p>Inside a transaction the statement is never retried. When the connection drops, the database rolls the
     * transaction back, so running the rest of the block on a new connection would save the statements after the
     * failure without the ones before it. The error is thrown instead, and {@link #executeTransaction} reports it.</p>
     *
     * @param error the error of the statement
     * @param attempts reconnections already tried for this statement
     * @throws SQLException the error, when the statement must not be retried
     */
    private void reconnectForRetry(SQLException error, int attempts) throws SQLException {
        if (isConnected()) {
            throw error;
        }
        if (disconnectedOnPurpose) {
            throw disconnectedError(error);
        }
        if (!autoReconnect) {
            throw error;
        }
        if (!autoCommit) {
            throw new SQLException("Connection lost inside a transaction: the database rolled the transaction back,"
                    + " so none of its statements were saved", error.getSQLState(), error);
        }
        if (attempts >= maxReconnectAttempts) {
            throw error;
        }
        reconnect(true);
    }

    /**
     * Starts a transaction: creates its savepoint, opening the connection again first when it was lost (with
     * {@code autoReconnect}). Nothing of the transaction has run yet, so reconnecting here loses nothing.
     *
     * @return the savepoint that {@link #executeTransaction} rolls back to or commits
     * @throws SQLException if the connection cannot be used or opened again
     */
    private Savepoint beginTransaction() throws SQLException {
        if (!isConnected() && disconnectedOnPurpose) {
            throw disconnectedError(null);
        }
        if (!isConnected() && autoReconnect) {
            reconnect(true);
        }
        try {
            return createSavepoint();
        } catch (SQLException error) {
            if (isConnected() || !autoReconnect) {
                throw error;
            }
            reconnect(true);
            return createSavepoint();
        }
    }

    /**
     * Creates a savepoint for the next statement, unless a transaction or auto-commit is active.
     *
     * @return the savepoint, or {@code null} when none is needed
     * @throws SQLException if the savepoint cannot be created
     */
    protected Savepoint createSavepoint() throws SQLException {
        return getConnection().getAutoCommit() || !autoCommit ? null : getConnection().setSavepoint();
    }

    /**
     * Rolls back to the savepoint (or the whole transaction if that fails). Does nothing for {@code null}.
     *
     * @param savepoint the savepoint returned by {@link #createSavepoint()}
     */
    protected void rollback(Savepoint savepoint) {
        if (savepoint == null) {
            return;
        }
        try {
            getConnection().rollback(savepoint);
            // Savepoints only exist outside executeTransaction, where every statement is its own unit of work:
            // end the implicit transaction so no lock or "idle in transaction" session is left behind.
            getConnection().commit();
        } catch (SQLException rollbackError) {
            LogDatabase.printError(rollbackError);
            try {
                getConnection().rollback();
            } catch (SQLException fullRollbackError) {
                LogDatabase.printError(fullRollbackError);
            }
        }
    }

    /**
     * Commits the current work unless a transaction is in progress; rolls back if the commit fails.
     *
     * @param savepoint the savepoint to roll back to on failure
     * @throws SQLException if the commit fails
     */
    protected void commit(Savepoint savepoint) throws SQLException {
        try {
            if (!getConnection().getAutoCommit() && autoCommit) {
                getConnection().commit();
            }
        } catch (SQLException ex) {
            rollback(savepoint);
            throw ex;
        }
    }

    /**
     * A read of JDBC metadata, see {@link #readMetadata(MetadataRead)}.
     *
     * @param <R> the result type
     */
    @FunctionalInterface
    protected interface MetadataRead<R> {

        /**
         * Reads the metadata.
         *
         * @param metaData the metadata of the connection
         * @return the result
         * @throws SQLException if the metadata cannot be read
         */
        R read(DatabaseMetaData metaData) throws SQLException;
    }

    /**
     * Reads JDBC metadata as one unit of work. Drivers answer metadata calls with queries of their own, so outside
     * {@link #executeTransaction(DatabaseTransaction)} a failed read is rolled back like any other statement:
     * otherwise PostgreSQL would keep refusing every later statement with "current transaction is aborted".
     *
     * @param <R> the result type
     * @param read the read
     * @return the result of the read
     * @throws SQLException if the metadata cannot be read
     */
    protected <R> R readMetadata(MetadataRead<R> read) throws SQLException {
        Savepoint savepoint = createSavepoint();
        R result;
        try {
            result = read.read(getConnection().getMetaData());
        } catch (SQLException | RuntimeException ex) {
            rollback(savepoint);
            throw ex;
        }
        commit(savepoint);
        return result;
    }

    /**
     * Rejects names that no table can have, before they reach a metadata query.
     *
     * @param name the table name
     * @throws IllegalArgumentException when the name is {@code null}, empty or contains NUL
     */
    private static void checkMetadataName(String name) {
        if (name == null || name.isEmpty() || name.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Table name cannot be empty or contain NUL");
        }
    }

    /**
     * Prepares a statement, binds the parameters, runs the callback and commits (or rolls back on error).
     *
     * @param query the SQL with {@code ?} placeholders
     * @param returnKeys {@code true} to request generated keys
     * @param databasePreparedStatement the code that executes the statement
     * @param param the values to bind
     * @throws SQLException if the statement fails
     * @throws Exception if the callback fails
     */
    protected void executePreparedStatement(String query, boolean returnKeys, DatabasePreparedStatement databasePreparedStatement, Object... param) throws SQLException, Exception {
        PreparedStatement stmt = createPreparedStatement(query, returnKeys, param);
        try {
            Savepoint savepoint = createSavepoint();
            try {
                databasePreparedStatement.run(stmt);
            } catch (Exception ex) {
                rollback(savepoint);
                throw ex;
            }
            commit(savepoint);
        } finally {
            closeQuietly(stmt);
        }

    }

    /**
     * Creates a plain statement, runs the callback and commits (or rolls back on error).
     *
     * @param databaseStatement the code that executes the statement
     * @throws SQLException if the statement fails
     * @throws Exception if the callback fails
     */
    protected void executeStatement(DatabaseStatement databaseStatement) throws SQLException, Exception {
        Statement stmt = createStatement();
        try {
            Savepoint savepoint = createSavepoint();
            try {
                databaseStatement.run(stmt);
            } catch (Exception ex) {
                rollback(savepoint);
                throw ex;
            }
            commit(savepoint);
        } finally {
            closeQuietly(stmt);
        }
    }

    /**
     * Executes a statement and passes its generated keys to the callback.
     *
     * <p><b>The SQL is executed as given:</b> never concatenate user input into it.</p>
     *
     * @param callback receives the generated keys, or {@code null} when the statement returned none
     * @param query the SQL statement
     * @throws SQLException if the statement fails
     * @throws Exception if the callback fails
     */
    public void tryExecuteReturnigGeneratedKeys(DatabaseResultset callback, String query) throws SQLException, Exception {
        tryExecuteReturnigGeneratedKeys(callback, query, 0);
    }

    /**
     * Runs a statement and hands its generated keys to the callback; when the connection was lost, reconnects and retries up to {@code maxReconnectAttempts} times.
     *
     * @param callback receives the result set
     * @param query the SQL
     * @param attempts reconnections already tried
     * @throws SQLException if the statement fails (after the reconnections allowed)
     * @throws Exception if the callback fails
     */
    private void tryExecuteReturnigGeneratedKeys(DatabaseResultset callback, String query, int attempts) throws SQLException, Exception {
        try {
            executeStatement((Statement statement) -> {
                ResultSet resultSet = null;
                printQuery(query, statement);
                // execute() returns false for an INSERT (its first result is an update count), so the keys are read
                // whatever it returns
                statement.execute(query, Statement.RETURN_GENERATED_KEYS);
                resultSet = statement.getGeneratedKeys();
                try {
                    callback.run(resultSet);
                } catch (Exception ex) {
                    throw ex;
                } finally {
                    if (resultSet != null) {
                        resultSet.close();
                    }
                }
            });
        } catch (SQLException ex) {
            reconnectForRetry(ex, attempts);
            tryExecuteReturnigGeneratedKeys(callback, query, attempts + 1);
        }
    }

    /**
     * Executes a statement and returns the first row of generated keys, without throwing.
     *
     * <p><b>The SQL is executed as given.</b></p>
     *
     * @param query the SQL statement
     * @return the keys by column label, or {@code null} on error
     */
    public JsonObject executeReturnigGeneratedKeysAsJson(String query) {
        try {
            return tryExecuteReturnigGeneratedKeysAsJson(query);
        } catch (Exception e) {
            LogDatabase.printError(e);
            return null;
        }
    }

    /**
     * Executes a statement and returns the first row of generated keys.
     *
     * <p><b>The SQL is executed as given.</b></p>
     *
     * @param query the SQL statement
     * @return the keys by column label (empty when none)
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public JsonObject tryExecuteReturnigGeneratedKeysAsJson(String query) throws SQLException, Exception {
        JsonObject json = new JsonObject();
        tryExecuteReturnigGeneratedKeys((resultSet) -> {
            if (resultSet != null) {
                try {
                    ResultSetMetaData resultSetMetaData = resultSet.getMetaData();
                    if (resultSet.next()) {
                        for (int col = 1; col <= resultSetMetaData.getColumnCount(); col++) {
                            Object value = resultSet.getObject(col);
                            if (value == null) {
                                json.add(resultSetMetaData.getColumnLabel(col), JsonNull.INSTANCE);
                            } else if (Number.class.isInstance(value)) {
                                json.addProperty(resultSetMetaData.getColumnLabel(col), (Number) value);
                            } else if (Boolean.class.isInstance(value)) {
                                json.addProperty(resultSetMetaData.getColumnLabel(col), (Boolean) value);
                            } else if (Date.class.isInstance(value)) {
                                json.add(resultSetMetaData.getColumnLabel(col), CastUtil.toJson((Date) value));
                            } else {
                                json.addProperty(resultSetMetaData.getColumnLabel(col), textValue(value));
                            }
                        }
                    }
                } catch (SQLException e) {
                    throw e;
                }
            }
        }, query);

        return json;
    }

    /**
     * Executes a parameterized statement and returns the first row of generated keys, without throwing.
     *
     * @param query the SQL statement with {@code ?} placeholders
     * @param param the values to bind
     * @return the keys by column label, or {@code null} on error
     */
    public JsonObject executeReturnigGeneratedKeysAsJson(String query, Object... param) {
        try {
            return tryExecuteReturnigGeneratedKeysAsJson(query, param);
        } catch (Exception e) {
            LogDatabase.printError(e);
            return null;
        }
    }

    /**
     * Executes a parameterized statement and returns the first row of generated keys.
     *
     * <p>SQLite returns {@code last_insert_rowid()}, MySQL {@code GENERATED_KEY} and PostgreSQL the whole inserted row.</p>
     *
     * @param query the SQL statement with {@code ?} placeholders
     * @param param the values to bind
     * @return the keys by column label (empty when none)
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public JsonObject tryExecuteReturnigGeneratedKeysAsJson(String query, Object... param) throws SQLException, Exception {
        JsonObject json = new JsonObject();
        tryExecuteReturnigGeneratedKeys((resultSet) -> {
            if (resultSet != null) {
                ResultSetMetaData resultSetMetaData = resultSet.getMetaData();
                if (resultSet.next()) {
                    for (int col = 1; col <= resultSetMetaData.getColumnCount(); col++) {
                        Object value = resultSet.getObject(col);
                        json.add(resultSetMetaData.getColumnLabel(col), CastUtil.sqlToJson(value));
                    }
                }
            }
        }, query, param);
        return json;
    }

    /**
     * Executes a parameterized statement and passes its generated keys to the callback.
     *
     * @param callback receives the generated keys, or {@code null} when no row was affected
     * @param query the SQL statement with {@code ?} placeholders
     * @param param the values to bind
     * @throws SQLException if the statement fails
     * @throws Exception if the callback fails
     */
    public void tryExecuteReturnigGeneratedKeys(DatabaseResultset callback, String query, Object... param) throws SQLException, Exception {
        tryExecuteReturnigGeneratedKeys(callback, query, 0, param);
    }

    /**
     * Runs a statement with parameters and hands its generated keys to the callback; when the connection was lost, reconnects and retries up to {@code maxReconnectAttempts} times.
     *
     * @param callback receives the result set
     * @param query the SQL
     * @param attempts reconnections already tried
     * @param param the values to bind
     * @throws SQLException if the statement fails (after the reconnections allowed)
     * @throws Exception if the callback fails
     */
    private void tryExecuteReturnigGeneratedKeys(DatabaseResultset callback, String query, int attempts, Object... param) throws SQLException, Exception {
        try {
            executePreparedStatement(query, true, (PreparedStatement statement) -> {
                ResultSet resultSet = null;
                if (statement.executeUpdate() > 0) {
                    resultSet = statement.getGeneratedKeys();
                }
                try {
                    callback.run(resultSet);
                } catch (Exception ex) {
                    throw ex;
                } finally {
                    if (resultSet != null) {
                        resultSet.close();
                    }
                }
            }, param);

        } catch (SQLException ex) {
            reconnectForRetry(ex, attempts);
            tryExecuteReturnigGeneratedKeys(callback, query, attempts + 1, param);
        }

    }

    /**
     * Runs a query and passes the open {@link java.sql.ResultSet} to the callback (closed afterwards).
     *
     * <p><b>The SQL is executed as given:</b> never concatenate user input into it.</p>
     *
     * @param callback reads the result set
     * @param query the SQL query
     * @throws SQLException if the query fails
     * @throws Exception if the callback fails
     */
    public void tryExecute(DatabaseResultset callback, String query) throws SQLException, Exception {
        tryExecute(callback, query, 0);
    }

    /**
     * Runs a query and hands the result set to the callback; when the connection was lost, reconnects and retries up to {@code maxReconnectAttempts} times.
     *
     * @param callback receives the result set
     * @param query the SQL
     * @param attempts reconnections already tried
     * @throws SQLException if the statement fails (after the reconnections allowed)
     * @throws Exception if the callback fails
     */
    private void tryExecute(DatabaseResultset callback, String query, int attempts) throws SQLException, Exception {
        try {
            executeStatement((Statement statement) -> {
                printQuery(query, statement);
                ResultSet resultSet = statement.executeQuery(query);
                try {
                    callback.run(resultSet);
                } catch (Exception ex) {
                    throw ex;
                } finally {
                    if (resultSet != null) {
                        resultSet.close();
                    }
                }
            });
        } catch (SQLException ex) {
            reconnectForRetry(ex, attempts);
            tryExecute(callback, query, attempts + 1);
        }
    }

    /**
     * Runs a parameterized query and passes the open {@link java.sql.ResultSet} to the callback (closed afterwards).
     *
     * <pre>{@code
     * db.tryExecute(rs -> {
     *     while (rs.next()) System.out.println(rs.getString("name"));
     * }, "SELECT name FROM users WHERE id > ?", 0);
     * }</pre>
     *
     * @param callback reads the result set
     * @param query the SQL query with {@code ?} placeholders
     * @param param the values to bind
     * @throws SQLException if the query fails
     * @throws Exception if the callback fails
     */
    public void tryExecute(DatabaseResultset callback, String query, Object... param) throws SQLException, Exception {
        tryExecute(callback, query, 0, param);
    }

    /**
     * Runs a query with parameters and hands the result set to the callback; when the connection was lost, reconnects and retries up to {@code maxReconnectAttempts} times.
     *
     * @param callback receives the result set
     * @param query the SQL
     * @param attempts reconnections already tried
     * @param param the values to bind
     * @throws SQLException if the statement fails (after the reconnections allowed)
     * @throws Exception if the callback fails
     */
    private void tryExecute(DatabaseResultset callback, String query, int attempts, Object... param) throws SQLException, Exception {
        try {
            executePreparedStatement(query, false, (PreparedStatement statement) -> {
                ResultSet resultSet = statement.executeQuery();
                try {
                    callback.run(resultSet);
                } catch (Exception ex) {
                    throw ex;
                } finally {
                    if (resultSet != null) {
                        resultSet.close();
                    }
                }
            }, param);

        } catch (SQLException ex) {
            reconnectForRetry(ex, attempts);
            tryExecute(callback, query, attempts + 1, param);
        }
    }

    /**
     * Executes a parameterized INSERT, UPDATE, DELETE or DDL statement without throwing.
     *
     * @param query the SQL statement with {@code ?} placeholders
     * @param param the values to bind
     * @return the number of affected rows, or {@code -1} on error
     */
    public int executeUpdate(String query, Object... param) {
        try {
            return tryExecuteUpdate(query, param);
        } catch (Exception e) {
            LogDatabase.printError(e);
            return -1;
        }
    }

    /**
     * Executes an INSERT, UPDATE, DELETE or DDL statement without throwing. <b>The SQL is executed as given.</b>
     *
     * @param query the SQL statement
     * @return the number of affected rows, or {@code -1} on error
     */
    public int executeUpdate(String query) {
        try {
            return tryExecuteUpdate(query);
        } catch (Exception e) {
            LogDatabase.printError(e);
            return -1;
        }
    }

    /**
     * Executes a parameterized INSERT, UPDATE, DELETE or DDL statement.
     *
     * @param query the SQL statement with {@code ?} placeholders
     * @param param the values to bind
     * @return the number of affected rows
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public int tryExecuteUpdate(String query, Object... param) throws SQLException, Exception {
        return tryExecuteUpdate(query, 0, param);
    }

    /**
     * Runs an update with parameters; when the connection was lost, reconnects and retries up to {@code maxReconnectAttempts} times.
     *
     * @param query the SQL
     * @param attempts reconnections already tried
     * @param param the values to bind
     * @return the number of rows changed
     * @throws SQLException if the statement fails (after the reconnections allowed)
     * @throws Exception if the callback fails
     */
    private int tryExecuteUpdate(String query, int attempts, Object... param) throws SQLException, Exception {
        try {
            int[] total = new int[1];
            executePreparedStatement(query, false, (PreparedStatement statement) -> {
                total[0] = statement.executeUpdate();
            }, param);
            return total[0];

        } catch (SQLException ex) {
            reconnectForRetry(ex, attempts);
            return tryExecuteUpdate(query, attempts + 1, param);
        }
    }

    /**
     * Executes any statement without throwing. <b>The SQL is executed as given.</b>
     *
     * @param query the SQL statement
     * @return {@code true} when the statement produced a result set, {@code false} otherwise or on error
     */
    public boolean executeVoid(String query) {
        try {
            return tryExecuteVoid(query);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }
    }

    /**
     * Executes any statement (typically DDL). <b>The SQL is executed as given.</b>
     *
     * @param query the SQL statement
     * @return {@code true} when the statement produced a result set
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public boolean tryExecuteVoid(String query) throws SQLException, Exception {
        return tryExecuteVoid(query, 0);
    }

    /**
     * Runs a statement; when the connection was lost, reconnects and retries up to {@code maxReconnectAttempts} times.
     *
     * @param query the SQL
     * @param attempts reconnections already tried
     * @return what {@link java.sql.Statement#execute(String)} returns
     * @throws SQLException if the statement fails (after the reconnections allowed)
     * @throws Exception if the callback fails
     */
    private boolean tryExecuteVoid(String query, int attempts) throws SQLException, Exception {
        try {
            boolean[] exe = new boolean[1];
            executeStatement((Statement statement) -> {
                printQuery(query, statement);
                exe[0] = statement.execute(query);
                ResultSet resultSet = statement.getResultSet();
                try {
                    if (resultSet != null) {
                        resultSet.close();
                    }
                } catch (Exception ex) {
                    throw ex;
                }
            });
            return exe[0];
        } catch (SQLException ex) {
            reconnectForRetry(ex, attempts);
            return tryExecuteVoid(query, attempts + 1);
        }
    }

    /**
     * Executes any parameterized statement without throwing.
     *
     * @param query the SQL statement with {@code ?} placeholders
     * @param param the values to bind
     * @return {@code true} when the statement produced a result set, {@code false} otherwise or on error
     */
    public boolean executeVoid(String query, Object... param) {
        try {
            return tryExecuteVoid(query, param);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }
    }

    /**
     * Executes any parameterized statement.
     *
     * @param query the SQL statement with {@code ?} placeholders
     * @param param the values to bind
     * @return {@code true} when the statement produced a result set
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public boolean tryExecuteVoid(String query, Object... param) throws SQLException, Exception {
        return tryExecuteVoid(query, 0, param);
    }

    /**
     * Runs a statement with parameters; when the connection was lost, reconnects and retries up to {@code maxReconnectAttempts} times.
     *
     * @param query the SQL
     * @param attempts reconnections already tried
     * @param param the values to bind
     * @return what {@link java.sql.Statement#execute(String)} returns
     * @throws SQLException if the statement fails (after the reconnections allowed)
     * @throws Exception if the callback fails
     */
    private boolean tryExecuteVoid(String query, int attempts, Object... param) throws SQLException, Exception {
        try {
            boolean[] exe = new boolean[1];
            executePreparedStatement(query, false, (PreparedStatement statement) -> {
                exe[0] = statement.execute();
                ResultSet resultSet = statement.getResultSet();
                try {
                    if (resultSet != null) {
                        resultSet.close();
                    }
                } catch (Exception ex) {
                    throw ex;
                }
            }, param);
            return exe[0];
        } catch (SQLException ex) {
            reconnectForRetry(ex, attempts);
            return tryExecuteVoid(query, attempts + 1, param);
        }
    }

    /**
     * Executes an INSERT, UPDATE, DELETE or DDL statement. <b>The SQL is executed as given.</b>
     *
     * @param query the SQL statement
     * @return the number of affected rows
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    public int tryExecuteUpdate(String query) throws SQLException, Exception {
        return tryExecuteUpdate(query, 0);
    }

    /**
     * Runs an update; when the connection was lost, reconnects and retries up to {@code maxReconnectAttempts} times.
     *
     * @param query the SQL
     * @param attempts reconnections already tried
     * @return the number of rows changed
     * @throws SQLException if the statement fails (after the reconnections allowed)
     * @throws Exception if the callback fails
     */
    private int tryExecuteUpdate(String query, int attempts) throws SQLException, Exception {
        try {
            int[] total = new int[1];
            executeStatement((Statement statement) -> {
                printQuery(query, statement);
                total[0] = statement.executeUpdate(query);
            });
            return total[0];
        } catch (SQLException ex) {
            reconnectForRetry(ex, attempts);
            return tryExecuteUpdate(query, attempts + 1);
        }
    }

    /**
     * Lists the tables of the connection using JDBC metadata.
     *
     * @return one object per table with the lower-cased metadata columns ({@code table_name}, {@code table_schem}...)
     * @throws SQLException if the metadata cannot be read
     */
    public JsonArray getTablesAsJson() throws SQLException {
        String[] types = {"TABLE"};
        return readMetadata(dm -> {
            JsonArray array = new JsonArray();
            try (ResultSet tables = dm.getTables(null, null, "%", types)) {
                while (tables.next()) {
                    JsonObject data = new JsonObject();
                    for (int i = 0; i < tables.getMetaData().getColumnCount(); i++) {
                        data.addProperty(tables.getMetaData().getColumnLabel(i + 1).toLowerCase(java.util.Locale.ROOT), tables.getString(i + 1));
                    }
                    array.add(data);
                }
            }
            return array;
        });
    }

    /**
     * Lists the table names of the connection.
     *
     * @return the table names
     * @throws SQLException if the metadata cannot be read
     */
    public String[] getTables() throws SQLException {
        JsonArray json = getTablesAsJson();
        String[] tables = new String[json.size()];
        for (int i = 0; i < tables.length; i++) {
            tables[i] = json.get(i).getAsJsonObject().get("table_name").getAsString();
        }
        return tables;
    }

    /**
     * Describes the columns of a table.
     *
     * @param table the table name
     * @return {@code {"column": {"type", "size", "decimal", "precision", "nullable", "default_value", "data_type",
     * "jdbc_type", "autoincrement"}}}
     * @throws SQLException if the metadata cannot be read
     */
    public JsonObject getColumnsAsJson(String table) throws SQLException {
        checkMetadataName(table);
        return readMetadata(dm -> {
            JsonObject json = new JsonObject();
            try (ResultSet meta = dm.getColumns(null, null, table, null)) {
                while (meta.next()) {
                    String column = meta.getString("COLUMN_NAME");
                    JsonObject data = new JsonObject();
                    String type = meta.getString("TYPE_NAME").toUpperCase(java.util.Locale.ROOT);
                    long size = meta.getLong("COLUMN_SIZE");
                    long dec = meta.getLong("DECIMAL_DIGITS");
                    long prec = meta.getLong("NUM_PREC_RADIX");
                    boolean nullable = meta.getBoolean("NULLABLE");
                    String value = meta.getString("COLUMN_DEF");
                    // System.out.println(type);
                    int dataType = meta.getInt("DATA_TYPE");
                    boolean autoincrement = meta.getString("IS_AUTOINCREMENT").equals("YES");
                    String jdbctype = java.sql.JDBCType.valueOf(dataType).getName();
                    data.addProperty("type", type);
                    data.addProperty("size", size);
                    data.addProperty("decimal", dec);
                    data.addProperty("precision", prec);
                    data.addProperty("nullable", nullable);
                    data.addProperty("default_value", value);
                    data.addProperty("data_type", dataType);
                    data.addProperty("jdbc_type", jdbctype);
                    data.addProperty("autoincrement", autoincrement);
                    json.add(column, data);
                }
            }
            return json;
        });
    }

    /**
     * Reads the columns of a table as migration columns, including their existing indexes, {@code UNIQUE} (a unique
     * index or constraint over that column alone, see {@link github.alexozk.database.migration.Column#getUniqueIndexName()})
     * and foreign keys (referenced table and column, {@code ON DELETE} and {@code ON UPDATE} actions).
     *
     * @param table the table name
     * @return the columns in database order
     * @throws SQLException if the metadata cannot be read
     */
    public github.alexozk.database.migration.Column[] getColumns(String table) throws SQLException {
        checkMetadataName(table);
        List<github.alexozk.database.migration.Column> cols = readMetadata(dm -> {
            List<github.alexozk.database.migration.Column> found = new ArrayList<>();
            try (ResultSet meta = dm.getColumns(null, null, table, null)) {
                while (meta.next()) {
                    String column = meta.getString("COLUMN_NAME");
                    String type = meta.getString("TYPE_NAME").toUpperCase(java.util.Locale.ROOT);
                    long size = meta.getLong("COLUMN_SIZE");
                    long dec = meta.getLong("DECIMAL_DIGITS");
                    long prec = meta.getLong("NUM_PREC_RADIX");
                    boolean nullable = meta.getBoolean("NULLABLE");
                    String value = meta.getString("COLUMN_DEF");
                    int dataType = meta.getInt("DATA_TYPE");
                    String typeName = meta.getString("TYPE_NAME");
                    String auto = meta.findColumn("IS_AUTOINCREMENT") == -1 ? null : meta.getString("IS_AUTOINCREMENT");
                    boolean autoincrement = auto != null ? auto.equals("YES") : false;
                    github.alexozk.database.migration.Column col = getDialect().castTypeSQL(column, type, typeName, dataType, size, prec, dec, nullable, autoincrement, value, null, null);
                    col.setNativeType(metadataType(typeName, dataType, size, dec));
                    found.add(col);
                }
            }
            return found;
        });
        java.util.Map<String, String> declared = getDeclaredColumnTypes(table);
        if (declared != null) {
            for (github.alexozk.database.migration.Column column : cols) {
                if (declared.containsKey(column.getName())) {
                    column.setNativeType(declared.get(column.getName()));
                }
            }
        }
        java.util.Set<String> primaryKey = readMetadata(dm -> {
            java.util.Set<String> names = new java.util.HashSet<>();
            try (ResultSet keys = dm.getPrimaryKeys(con.getCatalog(), null, table)) {
                while (keys.next()) {
                    names.add(keys.getString("COLUMN_NAME"));
                }
            }
            return names;
        });
        readMetadata(dm -> {
            java.util.Map<String, List<String>> uniqueIndexes = new java.util.LinkedHashMap<>();
            try (ResultSet indexes = dm.getIndexInfo(con.getCatalog(), null, table, false, false)) {
                while (indexes.next()) {
                    String columnName = indexes.getString("COLUMN_NAME");
                    String indexName = indexes.getString("INDEX_NAME");
                    if (columnName == null || indexName == null) {
                        continue;
                    }
                    if (!indexes.getBoolean("NON_UNIQUE")) {
                        uniqueIndexes.computeIfAbsent(indexName, k -> new ArrayList<>()).add(columnName);
                    }
                    for (github.alexozk.database.migration.Column column : cols) {
                        if (column.getName().equals(columnName)) {
                            column.setIndex(true);
                            column.setIndexName(indexName);
                            column.addExistingIndex(indexName);
                        }
                    }
                }
            }
            // a unique index over one column (other than the primary key) makes that column UNIQUE
            for (java.util.Map.Entry<String, List<String>> index : uniqueIndexes.entrySet()) {
                if (index.getValue().size() != 1 || primaryKey.contains(index.getValue().get(0))) {
                    continue;
                }
                for (github.alexozk.database.migration.Column column : cols) {
                    if (column.getName().equals(index.getValue().get(0))) {
                        column.setUnique(true);
                        column.setUniqueIndexName(index.getKey());
                    }
                }
            }
            return null;
        });
        readMetadata(dm -> {
            try (ResultSet keys = dm.getImportedKeys(null, null, table)) {
                while (keys.next()) {
                    String columnName = keys.getString("FKCOLUMN_NAME");
                    for (github.alexozk.database.migration.Column column : cols) {
                        if (column.getName().equals(columnName)) {
                            column.foreignKey(keys.getString("PKTABLE_NAME"), keys.getString("PKCOLUMN_NAME"));
                            column.setOnDelete(foreignKeyRule(keys.getShort("DELETE_RULE")));
                            column.setOnUpdate(foreignKeyRule(keys.getShort("UPDATE_RULE")));
                        }
                    }
                }
            }
            return null;
        });
        return cols.toArray(new github.alexozk.database.migration.Column[cols.size()]);
    }

    /**
     * Action of a foreign key from {@link DatabaseMetaData#getImportedKeys}: {@code CASCADE}, {@code SET NULL},
     * {@code SET DEFAULT}, {@code RESTRICT}, or {@code null} for {@code NO ACTION} (the default, which a model
     * declares by leaving {@code onDelete} empty).
     *
     * @param rule a {@code DatabaseMetaData.importedKey*} constant
     * @return the action, or {@code null} for {@code NO ACTION}
     */
    private static String foreignKeyRule(short rule) {
        switch (rule) {
            case DatabaseMetaData.importedKeyCascade:
                return "CASCADE";
            case DatabaseMetaData.importedKeySetNull:
                return "SET NULL";
            case DatabaseMetaData.importedKeySetDefault:
                return "SET DEFAULT";
            case DatabaseMetaData.importedKeyRestrict:
                return "RESTRICT";
            default:
                return null;
        }
    }

    /**
     * Type of a column rebuilt from JDBC metadata, used when {@link #getDeclaredColumnTypes(String)} has no answer.
     *
     * @param typeName the type name reported by the driver
     * @param dataType the {@link java.sql.Types} constant
     * @param size the column size
     * @param decimals the decimal digits
     * @return the SQL type, such as {@code VARCHAR(80)} or {@code DECIMAL(10,2)}
     */
    private static String metadataType(String typeName, int dataType, long size, long decimals) {
        switch (dataType) {
            case java.sql.Types.CHAR:
            case java.sql.Types.VARCHAR:
            case java.sql.Types.NCHAR:
            case java.sql.Types.NVARCHAR:
                return typeName + "(" + size + ")";
            case java.sql.Types.NUMERIC:
            case java.sql.Types.DECIMAL:
                return typeName + "(" + size + "," + decimals + ")";
            default:
                return typeName;
        }
    }

    /**
     * Returns the column types exactly as declared in the database catalog. Engines override this to read their own
     * catalog, which is more precise than JDBC metadata.
     *
     * @param table the table
     * @return column name mapped to its declared type, or {@code null} to keep the types from JDBC metadata
     * @throws SQLException if the catalog cannot be read
     */
    protected java.util.Map<String, String> getDeclaredColumnTypes(String table) throws SQLException {
        return null;
    }

    /**
     * Returns the statements that rebuild a table so that some of its columns get new types, for engines without
     * {@code ALTER COLUMN TYPE} (see {@link Dialect#changeColumnType}).
     *
     * @param table the table
     * @param changed the existing columns whose type changes to {@link github.alexozk.database.migration.Column#getTarget()}
     * @return the statements, in order
     * @throws SQLException if the table structure cannot be read
     * @throws UnsupportedOperationException when the engine cannot rebuild tables
     */
    public List<String> getRebuildTableQueries(Table table, github.alexozk.database.migration.Column[] changed) throws SQLException {
        throw new UnsupportedOperationException(getName() + " cannot change column types");
    }

    /**
     * Returns the statements that rebuild a table so that some of its columns get the {@code NOT NULL},
     * {@code UNIQUE} and {@code DEFAULT} of the model, for engines that cannot alter them (see
     * {@link Dialect#changeColumnFlags}).
     *
     * @param table the table
     * @param changed the existing columns whose flags change to those of
     * {@link github.alexozk.database.migration.Column#getTarget()}
     * @return the statements, in order
     * @throws SQLException if the table structure cannot be read
     * @throws UnsupportedOperationException when the engine cannot rebuild tables
     */
    public List<String> getRebuildFlagsQueries(Table table, github.alexozk.database.migration.Column[] changed) throws SQLException {
        throw new UnsupportedOperationException(getName() + " cannot change NOT NULL, UNIQUE or DEFAULT");
    }

    /**
     * Returns the statements that drop columns removed from a model.
     *
     * @param table the table
     * @param dropped the columns to drop
     * @return the statements, in order
     * @throws SQLException if the table structure cannot be read
     */
    public List<String> getDropColumnsQueries(Table table, github.alexozk.database.migration.Column[] dropped) throws SQLException {
        List<String> statements = new ArrayList<>();
        if (dropped.length > 0) {
            statements.add(getDialect().dropColumn(table, dropped));
        }
        return statements;
    }

    /**
     * Runs schema statements as one unit: inside a transaction, so engines with transactional DDL (PostgreSQL,
     * SQLite) leave the table untouched when one of them fails.
     *
     * @param statements the statements, in order
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public void tryExecuteSchemaChange(List<String> statements) throws SQLException, Exception {
        executeTransaction(db -> {
            for (String statement : statements) {
                db.tryExecuteVoid(statement);
            }
        });
    }

    /**
     * Creates the tables of the given models that do not exist yet. Existing tables are left untouched.
     *
     * @param models annotated model classes
     * @throws SQLException if the metadata cannot be read or a table cannot be created
     * @throws Exception on any other failure
     */
    public void createTableIfNotExist(Class<? extends Model>... models) throws SQLException, Exception {
        JsonArray lista = getTablesAsJson();
        if (lista == null) {
            return;
        }
        for (Class<? extends Model> model : models) {
            boolean exist = false;
            String table = ModelUtil.getTable(model);
            for (int i = 0; i < lista.size(); i++) {
                JsonElement nm = lista.get(i).getAsJsonObject().get("table_name");
                if (nm != null && !nm.isJsonNull()) {
                    String tabela = nm.getAsString();
                    if (tabela.equals(table)) {
                        exist = true;
                        break;
                    }
                }
            }
            if (!exist) {
                migrate(model, true, true).create();
            }
        }
    }

    /**
     * Returns whether a table exists.
     *
     * @param table the table name (case-sensitive)
     * @return {@code true} if it exists
     * @throws SQLException if the metadata cannot be read
     */
    public boolean hasTable(String table) throws SQLException {
        JsonArray lista = getTablesAsJson();
        if (lista == null) {
            return false;
        }
        for (int i = 0; i < lista.size(); i++) {
            JsonElement nm = lista.get(i).getAsJsonObject().get("table_name");
            if (nm != null && !nm.isJsonNull()) {
                String tabela = nm.getAsString();
                if (tabela.equals(table)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Changes the read-only flag of the connection without throwing.
     *
     * @param readOnly the new flag
     */
    public void setReadOnly(boolean readOnly) {
        try {
            trySetReadOnly(readOnly);
        } catch (SQLException e) {
            LogDatabase.printError(e);
        }
    }

    /**
     * Changes the read-only flag of the connection (not supported by SQLite after opening).
     *
     * @param readOnly the new flag
     * @throws SQLException if the driver rejects the change
     */
    public void trySetReadOnly(boolean readOnly) throws SQLException {
        con.setReadOnly(readOnly);
        openedReadOnly = readOnly; // a later automatic reconnection keeps this mode
    }

    /**
     * Returns whether the connection is read-only.
     *
     * @return the read-only flag
     * @throws SQLException if the driver cannot tell
     */
    public boolean isReadOnly() throws SQLException {
        return con.isReadOnly();
    }

    /**
     * Starts a query builder bound to this database.
     *
     * @return a new {@link Query}
     */
    public Query query() {
        return new Query(this);
    }

    /**
     * Returns a migration helper for a table, loaded with its current columns when it exists.
     *
     * @param name the table name
     * @return the table definition
     * @throws SQLException if the metadata cannot be read
     */
    public Table table(String name) throws SQLException {
        return new Table(name, this);
    }

    /**
     * Compares a model with its table and returns the pending migration (nothing is executed yet).
     *
     * @param model an annotated model class
     * @return the table with the model columns added, or {@code null} when the class has no {@code @Table}
     * @throws SQLException if the metadata cannot be read
     */
    public Table migrate(Class<? extends Model> model) throws SQLException {
        return migrate(model, true, true);
    }

    /**
     * Compares a model with its table and returns the pending migration (nothing is executed yet).
     *
     * @param model an annotated model class
     * @param createCols kept for compatibility (columns are always compared)
     * @param dropCols kept for compatibility (columns are always compared)
     * @return the table with the model columns added, or {@code null} when the class has no {@code @Table}
     * @throws SQLException if the metadata cannot be read
     */
    public Table migrate(Class<? extends Model> model, boolean createCols, boolean dropCols) throws SQLException {
        String tableName = ModelUtil.getTable(model);
        if (tableName == null) {
            return null;
        }
        Table table = table(ModelUtil.getTable(model));
        table.add(model);
        return table;
    }

    /**
     * Returns the SQL dialect used to render queries and DDL for this database.
     *
     * @return the dialect
     */
    public abstract Dialect getDialect();

    /**
     * Returns the next value of a serial column without consuming it.
     *
     * @param table the model class
     * @param column the serial column
     * @return the next id, or {@code null} when unknown
     */
    public Long getNextSequecialId(Class table, String column) {
        return getNextSequecialId(ModelUtil.getTable(table), column);
    }

    /**
     * Returns the next value of the model's {@code id} sequence without consuming it.
     *
     * @param table the model class
     * @return the next id, or {@code null} when unknown
     */
    public Long getNextSequecialId(Class table) {
        return getNextSequecialId(table, "id");
    }

    /**
     * Returns the next value of the table's {@code id} sequence without consuming it.
     *
     * @param table the table name
     * @return the next id, or {@code null} when unknown
     */
    public Long getNextSequecialId(String table) {
        return getNextSequecialId(table, "id");
    }

    /**
     * Returns the next value of a serial column without consuming it (PostgreSQL only).
     *
     * @param table the table name
     * @param column the serial column
     * @return the next id, or {@code null} when unknown
     * @throws UnsupportedOperationException on databases without sequences
     */
    public abstract Long getNextSequecialId(String table, String column);

    /**
     * Consumes and returns the next value of a serial column.
     *
     * @param table the model class
     * @param column the serial column
     * @return the id, or {@code null} when unknown
     */
    public Long getNextSequecialIdAndIncrement(Class table, String column) {
        return getNextSequecialIdAndIncrement(ModelUtil.getTable(table), column);
    }

    /**
     * Consumes and returns the next value of the model's {@code id} sequence.
     *
     * @param table the model class
     * @return the id, or {@code null} when unknown
     */
    public Long getNextSequecialIdAndIncrement(Class table) {
        return getNextSequecialIdAndIncrement(table, "id");
    }

    /**
     * Consumes and returns the next value of the table's {@code id} sequence.
     *
     * @param table the table name
     * @return the id, or {@code null} when unknown
     */
    public Long getNextSequecialIdAndIncrement(String table) {
        return getNextSequecialIdAndIncrement(table, "id");
    }

    /**
     * Consumes and returns the next value of a serial column (PostgreSQL only).
     *
     * @param table the table name
     * @param column the serial column
     * @return the id, or {@code null} when unknown
     * @throws UnsupportedOperationException on databases without sequences
     */
    public abstract Long getNextSequecialIdAndIncrement(String table, String column);

    /**
     * Moves the sequence of a serial column past the largest value in the table, after rows were inserted with
     * explicit ids, so that the next generated id does not collide with them. Only PostgreSQL needs it (MySQL
     * {@code AUTO_INCREMENT} and SQLite keys follow explicit ids on their own), so this does nothing elsewhere.
     *
     * @param table the table name
     * @param column the serial column
     * @throws SQLException if the sequence cannot be changed
     */
    public void syncSequence(String table, String column) throws SQLException {
    }

    /**
     * Executes the SQL script contained in a UTF-8 file (several statements separated by {@code ;}).
     *
     * @param sql the file
     * @return {@code true} when the script ran
     * @throws IOException if the file cannot be read
     * @throws SQLException if the SQL fails
     * @throws Exception on any other failure
     */
    public boolean tryExecuteFile(File sql) throws IOException, SQLException, Exception {
        String script = new String(java.nio.file.Files.readAllBytes(sql.toPath()), java.nio.charset.StandardCharsets.UTF_8);
        tryExecuteScript(script);
        return true;
    }

    /**
     * Executes a script with several statements in one call. Drivers that only run the first statement of
     * {@link Statement#execute(String)} override this method.
     *
     * @param script the SQL statements
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    protected void tryExecuteScript(String script) throws SQLException, Exception {
        tryExecuteVoid(script);
    }

    /**
     * Executes the SQL contained in a file without throwing.
     *
     * @param sql the file
     * @return {@code false} on error
     */
    public boolean executeFile(File sql) {
        try {
            return tryExecuteFile(sql);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }
    }

    /**
     * Executes the SQL contained in a file.
     *
     * @param dirSql the file path
     * @return {@code true} when the statement produced a result set
     * @throws IOException if the file cannot be read
     * @throws SQLException if the SQL fails
     * @throws Exception on any other failure
     */
    public boolean tryExecuteFile(String dirSql) throws IOException, SQLException, Exception {
        return tryExecuteFile(new File(dirSql));
    }

    /**
     * Executes the SQL contained in a file without throwing.
     *
     * @param dir the file path
     * @return {@code false} on error
     */
    public boolean executeFile(String dir) {
        try {
            return tryExecuteFile(dir);
        } catch (Exception ex) {
            LogDatabase.printError(ex);
            return false;
        }
    }

    /**
     * Creates a database on the server (auto-commit is enabled for the statement).
     *
     * @param database the database name
     * @return {@code true} when the database was created
     * @throws SQLException if the database cannot be created
     * @throws Exception on any other failure
     */
    public boolean tryCreateDatabase(String database) throws SQLException, Exception {
        executeWithAutoCommit(getDialect().createDatabase(database));
        return true;
    }

    /**
     * Runs a statement that the server refuses inside a transaction block (CREATE/DROP DATABASE).
     *
     * @param query the statement
     * @throws SQLException if the statement fails
     * @throws Exception on any other failure
     */
    private void executeWithAutoCommit(String query) throws SQLException, Exception {
        boolean auto = getConnection().getAutoCommit();
        getConnection().setAutoCommit(true);
        try {
            tryExecuteVoid(query);
        } finally {
            getConnection().setAutoCommit(auto);
        }
    }

    /**
     * Creates a database on the server without throwing.
     *
     * @param database the database name
     * @return {@code false} on error
     */
    public boolean createDatabase(String database) {
        try {
            return tryCreateDatabase(database);
        } catch (Exception e) {
            LogDatabase.printError(e);
        }
        return false;
    }

    /**
     * Drops a database from the server (auto-commit is enabled for the statement).
     *
     * @param database the database name
     * @return {@code true} when the database was dropped
     * @throws SQLException if the database cannot be dropped
     * @throws Exception on any other failure
     */
    public boolean tryDropDatabase(String database) throws SQLException, Exception {
        executeWithAutoCommit(getDialect().dropDatabase(database));
        return true;
    }

    /**
     * Drops a database from the server without throwing.
     *
     * @param database the database name
     * @return {@code false} on error
     */
    public boolean dropDatabase(String database) {
        try {
            return tryDropDatabase(database);
        } catch (Exception e) {
            LogDatabase.printError(e);
        }
        return false;
    }

    /**
     * Drops the configured database.
     *
     * @return the result of {@link #tryDropDatabase(String)}
     * @throws SQLException if the database cannot be dropped
     * @throws Exception on any other failure
     */
    public boolean tryDropDatabase() throws SQLException, Exception {
        return tryDropDatabase(getDatabase());
    }

    /**
     * Drops the configured database without throwing.
     *
     * @return {@code false} on error
     */
    public boolean dropDatabase() {
        try {
            return tryDropDatabase();
        } catch (Exception e) {
            LogDatabase.printError(e);
        }
        return false;
    }

    /**
     * Drops every table of the connection.
     *
     * @throws SQLException if a table cannot be dropped
     * @throws Exception on any other failure
     */
    public void dropAllTables() throws SQLException, Exception {
        String[] tables = getTables();
        for (String table : tables) {
            table(table).dropTable();
        }
    }

    /**
     * Describes the foreign keys declared by a table.
     *
     * @param table the table name
     * @return {@code {"fk_column": {"table", "foreign_table", "foreign_column", "fk_name", "pk_name", "update_rule",
     * "delete_rule"}}}, where {@code table} is the table that declares the key and {@code foreign_table}/
     * {@code foreign_column} are the referenced ones
     * @throws SQLException if the metadata cannot be read
     */
    public JsonObject foreingKeys(String table) throws SQLException {
        checkMetadataName(table);
        return readMetadata(dm -> {
            JsonObject json = new JsonObject();
            try (ResultSet rs = dm.getImportedKeys(null, null, table)) {
                while (rs.next()) {
                    JsonObject data = new JsonObject();
                    data.addProperty("table", rs.getString("fktable_name"));
                    data.addProperty("foreign_table", rs.getString("pktable_name"));
                    data.addProperty("foreign_column", rs.getString("pkcolumn_name"));
                    data.addProperty("fk_name", rs.getString("fk_name"));
                    data.addProperty("pk_name", rs.getString("pk_name"));
                    data.addProperty("update_rule", rs.getString("update_rule"));
                    data.addProperty("delete_rule", rs.getString("delete_rule"));
                    json.add(rs.getString("fkcolumn_name"), data);
                }
            }
            return json;
        });
    }

    /**
     * Describes the foreign keys of every table.
     *
     * @return {@code {"table": {...}}} for each table that declares foreign keys
     * @throws SQLException if the metadata cannot be read
     */
    public JsonObject foreingKeys() throws SQLException {
        String[] tables = getTables();
        JsonObject json = new JsonObject();
        for (String table : tables) {
            JsonObject data = foreingKeys(table);
            if (!data.keySet().isEmpty()) {
                json.add(table, data);
            }
        }
        return json;
    }

    /**
     * Lists the databases (catalogs) visible to this connection.
     *
     * @return the database names
     * @throws SQLException if the metadata cannot be read
     */
    public String[] getDatabases() throws SQLException {
        JsonArray json = getDatabasesAsJson();
        String[] databases = new String[json.size()];
        for (int i = 0; i < json.size(); i++) {
            databases[i] = json.get(i).getAsString();
        }
        return databases;
    }

    /**
     * Lists the databases (catalogs) visible to this connection.
     *
     * @return the database names as JSON strings
     * @throws SQLException if the metadata cannot be read
     */
    public JsonArray getDatabasesAsJson() throws SQLException {
        return readMetadata(dm -> {
            JsonArray json = new JsonArray();
            try (ResultSet rs = dm.getCatalogs()) {
                while (rs.next()) {
                    json.add(rs.getString("TABLE_CAT"));
                }
            }
            return json;
        });
    }

    /**
     * Starts a query that maps rows into instances of a model class.
     *
     * <pre>{@code
     * ModelList<User> adults = db.query(User.class).where("age", ">=", 18).tryGet();
     * }</pre>
     *
     * @param <M> the model type
     * @param classe the model class
     * @return a new {@link QueryModel}
     */
    public <M extends Model<M>> QueryModel<M> query(Class<M> classe) {
        return new QueryModel<>(classe, this);
    }

    /**
     * Returns the underlying JDBC connection.
     *
     * @return the connection, or {@code null} before the first connect
     */
    public Connection getConnection() {
        return con;
    }

    /**
     * Returns whether this connection prints the SQL it executes.
     *
     * @return the debugger flag
     */
    public boolean isDebugger() {
        return debugger;
    }

    /**
     * Enables or disables printing of every SQL statement executed by this connection.
     *
     * @param debugger {@code true} to print
     */
    public void setDebugger(boolean debugger) {
        this.debugger = debugger;
    }

    /**
     * Replaces the underlying JDBC connection.
     *
     * @param con the connection
     */
    protected void setCon(Connection con) {
        this.con = con;
    }

    /**
     * Returns the size of the database (bytes of the file for SQLite, {@code pg_database_size} for PostgreSQL).
     *
     * @return the size in bytes, or {@code -1} when unknown
     * @throws UnsupportedOperationException when the database cannot report it
     */
    public abstract long length();

    /**
     * Returns the human-readable database name, for example {@code PostgreSQL}.
     *
     * @return the name
     */
    public abstract String getName();

    /**
     * Returns whether failed statements are retried after reconnecting a lost connection.
     *
     * @return the auto-reconnect flag
     */
    public boolean isAutoreconnect() {
        return autoReconnect;
    }

    /**
     * Enables or disables retrying a statement after reconnecting a lost connection.
     *
     * @param autoReconnect {@code true} to retry
     */
    public void setAutoreconnect(boolean autoReconnect) {
        this.autoReconnect = autoReconnect;
    }

    /**
     * Returns the application name reported to the server.
     *
     * @return the name, or {@code null}
     */
    public String getApplicationName() {
        return applicationName;
    }

    /**
     * Sets the application name reported to the server (PostgreSQL {@code ApplicationName}).
     *
     * @param applicationName the name
     */
    public void setApplicationName(String applicationName) {
        this.applicationName = applicationName;
    }

    /**
     * Returns the connect timeout in seconds.
     *
     * @return the timeout
     */
    public int getConnectTimeout() {
        return connectTimeout;
    }

    /**
     * Sets the connect timeout in seconds.
     *
     * @param connectTimeout the timeout
     */
    public void setConnectTimeout(int connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    /**
     * Returns the socket (read) timeout in seconds.
     *
     * @return the timeout
     */
    public int getSocketTimeout() {
        return socketTimeout;
    }

    /**
     * Sets the socket (read) timeout in seconds.
     *
     * @param socketTimeout the timeout
     */
    public void setSocketTimeout(int socketTimeout) {
        this.socketTimeout = socketTimeout;
    }

    /**
     * Returns the login timeout in seconds.
     *
     * @return the timeout
     */
    public int getLoginTimeout() {
        return loginTimeout;
    }

    /**
     * Sets the login timeout in seconds.
     *
     * @param loginTimeout the timeout
     */
    public void setLoginTimeout(int loginTimeout) {
        this.loginTimeout = loginTimeout;
    }

    /**
     * Returns the driver properties used by the last connect (reused when reconnecting).
     *
     * @return the properties, or {@code null}
     */
    public Properties getProps() {
        return props;
    }

    /**
     * Sets the driver properties reused when reconnecting.
     *
     * @param props the properties
     */
    public void setProps(Properties props) {
        this.props = props;
    }

    /**
     * Returns how many times a statement is retried after reconnecting.
     *
     * @return the maximum attempts
     */
    public int getMaxReconnectAttempts() {
        return maxReconnectAttempts;
    }

    /**
     * Sets how many times a statement is retried after reconnecting.
     *
     * @param maxReconnectAttempts the maximum attempts
     */
    public void setMaxReconnectAttempts(int maxReconnectAttempts) {
        this.maxReconnectAttempts = maxReconnectAttempts;
    }

}
