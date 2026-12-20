# Java UniversalJDBC

One small Java API to talk to **PostgreSQL**, **MySQL** and **SQLite**: raw SQL with bound parameters, a fluent query builder, annotated models with JSON conversion, validation, listeners, transactions, connection pools and schema migrations.

📘 **Documentation site:** [alexozekoski.github.io/Database](https://alexozekoski.github.io/Database/) (source in [`docs/`](docs/index.html))

---

## Contents

- [Features](#features)
- [Requirements](#requirements)
- [Installation](#installation)
- [Quick start](#quick-start)
- [Connecting](#connecting)
- [Raw SQL and JSON results](#raw-sql-and-json-results)
- [Query builder](#query-builder)
- [Models](#models)
- [Queries from JSON](#queries-from-json)
- [Listeners](#listeners)
- [Validation](#validation)
- [Transactions](#transactions)
- [Threads and connection pools](#threads-and-connection-pools)
- [Migrations and seeders](#migrations-and-seeders)
- [Logging](#logging)
- [Running the tests](#running-the-tests)
- [Fixed defects](#fixed-defects)
- [Project structure](#project-structure)
- [Contributing](#contributing)

## Features

| | |
|---|---|
| **Same API, three databases** | `PostgreSQL`, `MySQL` and `SQLite` classes share the abstract `Database` API; SQL differences live in a `Dialect`. |
| **JSON first** | Every query can return a Gson `JsonArray` / `JsonObject`; models convert to and from JSON. |
| **Fluent query builder** | `where`, `orWhere`, `whereIn`, `between`, `isNull`, joins, `groupBy`, `orderBy`, `limit`, `offset`, `count`. |
| **Safe by default** | Values are always bound as `?` parameters; identifiers, operators, sort directions and join types are validated. |
| **Annotated models** | `@Table` / `@Column` map public fields; `ModelSerial` adds `id`, `created` and `updated`. |
| **Validation and listeners** | Annotation rules (`@ValidationString`, `@ValidationInteger`, ...), custom rules and lifecycle hooks. |
| **Transactions, threads, pools** | `executeTransaction`, `SynchronizedDatabase`, `PoolDatabase` and `PoolDynamicDatabase`. |
| **Migrations** | Create tables, add/rename/drop columns, change column types (keeping the data), create indexes and seed data from the model classes. |

## Requirements

- **Java 17 or newer** (the NetBeans project compiles with `javac.source=17`).
- Libraries shipped in [`lib/`](lib):

| Library | Jar | Used for |
|---|---|---|
| Gson | `gson-2.15.0.jar` | JSON (required) |
| PostgreSQL JDBC | `postgresql-42.7.14.jar` | PostgreSQL |
| MySQL Connector/J | `mysql-connector-j-26.10.0.jar` | MySQL |
| SQLite JDBC | `sqlite-jdbc-3.54.1.0.jar` | SQLite |

Only the driver of the database you use needs to be on the classpath (plus Gson). None of them needs extra jars for what this library uses (the SQLite driver logs through SLF4J only when it is present, and MySQL's protobuf dependency is only used by the X DevAPI). MySQL Connector/J 8 and later (`mysql-connector-j`) loads the driver class `com.mysql.cj.jdbc.Driver` automatically and targets MySQL Server 8.0 or newer.

## Installation

Build the jar with NetBeans (**Clean and Build**) or Ant (`ant jar`). The result is `dist/Database.jar`, with the libraries copied to `dist/lib/`.

```bash
java -cp "dist/Database.jar:dist/lib/*" com.example.App      # Linux / macOS
java -cp "dist/Database.jar;dist/lib/*" com.example.App      # Windows
```

## Quick start

```java
import github.alexozk.database.SQLite;

public class App {
    public static void main(String[] args) throws Exception {
        SQLite db = new SQLite("data/app.db");          // the file is created if it does not exist
        db.tryConnect();
        try {
            db.tryExecuteVoid("CREATE TABLE IF NOT EXISTS users (id INTEGER PRIMARY KEY, name TEXT)");
            db.tryExecuteUpdate("INSERT INTO users (name) VALUES (?)", "Ana");
            System.out.println(db.executeAsJson("SELECT * FROM users WHERE name = ?", "Ana"));
            // [{"id":1,"name":"Ana"}]
        } finally {
            db.tryDisconnect();
        }
    }
}
```

## Connecting

Every operation exists in two flavours:

- `tryXxx(...)` throws the JDBC exception (`tryConnect`, `tryExecuteUpdate`, `tryGet`, ...).
- `xxx(...)` never throws: it returns `false`, `null` or `-1` on error (`connect`, `executeUpdate`, `get`, ...). Call `LogDatabase.enable()` to print those errors.

### PostgreSQL and MySQL

```java
PostgreSQL postgres = new PostgreSQL("localhost", 5432, "user", "password", "mydatabase");
MySQL mysql = new MySQL("127.0.0.1", 3306, "root", "password", "mydatabase");

if (postgres.connect()) {
    System.out.println(postgres.executeAsJson("SELECT * FROM users"));
    postgres.disconnect();
} else {
    System.out.println("Not connected");
}

try {
    mysql.tryConnect();
    System.out.println(mysql.tryExecuteAsJson("SELECT * FROM users"));
    mysql.tryDisconnect();
} catch (Exception e) {
    System.out.println("Connection error: " + e.getMessage());
}
```

The port is an `Integer`. Pass `null` as the database name to connect to the server only (PostgreSQL/MySQL), and use `connectOrCreateDatabase()` to create the database when it does not exist yet.

### SQLite

```java
SQLite file = new SQLite("folder/mydbfile.db");       // or new SQLite(new File("folder/mydbfile.db"))
SQLite memory = new SQLite(":memory:");               // in-memory database, lost on disconnect
```

Foreign keys are enforced on SQLite like on PostgreSQL and MySQL: `ON DELETE CASCADE`/`SET NULL` run and orphan rows are rejected. SQLite itself leaves them off unless the connection asks, so `SQLite` opens every connection with `foreign_keys=true` when the given properties do not set `foreign_keys`. To turn enforcement off (for example to load data in any order):

```java
Properties props = new Properties();
props.setProperty("foreign_keys", "false");
file.tryConnect(props);
```

`PRAGMA foreign_keys = ...` sent with `tryExecuteVoid` has no effect, because SQLite ignores it inside the transaction every statement runs in. `dropAllTables()` suspends enforcement while it drops, so the order of the tables does not matter.

### Generic factory

```java
Database db = Database.create(PostgreSQL.JDBC, "localhost", 5432, "postgres", "postgres", "shop");
// or with a JSON configuration
JsonObject config = new JsonObject();
config.addProperty("jdbc", MySQL.JDBC);           // "postgresql", "mysql" or "sqlite"
config.addProperty("host", "127.0.0.1");
config.addProperty("port", 3306);
config.addProperty("user", "root");
config.addProperty("password", "password");
config.addProperty("database", "mydatabase");
config.addProperty("connect_timeout", 30);        // optional: login_timeout, socket_timeout,
config.addProperty("application_name", "my-app"); //           application_name, debugger
Database fromJson = Database.create(config);      // returns null for an unknown "jdbc"
```

### Connection helpers

| Method | Description |
|---|---|
| `isConnected()` | `true` while the JDBC connection is open. |
| `tryReconnect()` | Reopens a lost connection. Queries also reconnect automatically (`setAutoreconnect(false)` disables it; `setMaxReconnectAttempts(n)` limits it). |
| `getAutoReconnectCount()` / `getAutoReconnectAttempts()` | How many times statements and transactions reopened the lost connection on their own, and how many times they tried (opened or failed; attempts minus count = failures). `tryReconnect()` called by hand is not counted. An explicit `connect()` / `tryConnect()` and `resetAutoReconnectCounters()` set both back to zero. `SynchronizedDatabase` reports the counters of the database it wraps. |
| `disconnect()` | Closes the connection on purpose: from then on it is not reopened automatically (nor by `tryReconnect()`), statements fail with an `SQLException` (SQL state `08003`) until `connect()` is called again. `isDisconnectedOnPurpose()` tells. |
| `connect(true)` | Read-only connection (SQLite opens the file with `open_mode=1`). An automatic reconnection keeps the mode of the last `connect` or `setReadOnly`. |
| `getName()`, `getDialect()`, `getConnection()` | Database name, SQL dialect and raw `java.sql.Connection`. |

Host and database names are checked before they are written into the JDBC URL: the host may only hold host names, IP addresses (IPv6 in brackets), `:port` and commas between servers, otherwise `tryConnect` throws an `SQLException` with SQL state `08001`; the database name is percent-encoded (the drivers decode it back), so `?`, `&`, `/` or `#` in it name that database instead of adding driver properties such as `allowLoadLocalInfile`. A SQLite path with `?` is refused, because sqlite-jdbc would read the rest as connection settings. User and password always travel as driver properties, never in the URL.

Every open connection is listed in `Database.CONNECTIONS`, a synchronized `ArrayList`: a database enters when it connects and leaves when it is disconnected (or when a connection attempt fails). A `SynchronizedDatabase` is listed in place of the database it wraps, also after automatic reconnections, and a pool lists each of its connections. Iterate it inside a `synchronized` block:

```java
synchronized (Database.CONNECTIONS) {
    for (Database open : Database.CONNECTIONS) {
        System.out.println(open.getName());
    }
}
```

## Raw SQL and JSON results

```java
db.tryExecuteUpdate("INSERT INTO users (name, age) VALUES (?, ?)", "Ana", 31);   // affected rows

JsonArray rows = db.executeAsJson("SELECT id, name FROM users WHERE age > ?", 18);
// [{"id":1,"name":"Ana"}]

JsonObject table = db.executeAsJsonObject("SELECT id, name FROM users");
// {"head":["id","name"],"body":[{"id":1,"name":"Ana"}]}

db.tryExecute(rs -> {                                // stream a ResultSet
    while (rs.next()) {
        System.out.println(rs.getString("name"));
    }
}, "SELECT name FROM users WHERE id > ?", 0);

JsonObject keys = db.tryExecuteReturnigGeneratedKeysAsJson("INSERT INTO users (name) VALUES (?)", "Bruno");
db.tryExecuteFile(new File("schema.sql"));           // runs the SQL in the file
```

> ⚠️ Overloads **without** parameters (`executeAsJson(String)`, `tryExecuteUpdate(String)`, ...) run the SQL text exactly as given. Never concatenate user input into it: pass values as parameters.

### Metadata

```java
String[] tables = db.getTables();                    // ["users", ...]
JsonArray tablesJson = db.getTablesAsJson();         // [{"table_name":"users", ...}]
JsonObject columns = db.getColumnsAsJson("users");   // {"id":{"type":"INTEGER","nullable":false,...},...}
boolean exists = db.hasTable("users");
JsonObject foreignKeys = db.foreingKeys("orders");   // {"user_id":{"table":"orders","foreign_table":"users","foreign_column":"id",...}}
Column[] cols = db.getColumns("orders");             // migration columns with type, NOT NULL, indexes and foreign keys
db.dropAllTables();
```

## Query builder

`db.query()` returns a `Query` bound to the database.

```java
Query<?> query = db.query().table("users")
        .select("id", "name")
        .where("active", true)
        .where("age", ">=", 18)
        .orWhere("role", "admin")
        .whereIn("city", Arrays.asList("Recife", "Natal"))
        .between("created", start, end)
        .isNotNull("email")
        .orderByDesc("id")
        .limit(20)
        .offset(40);

JsonArray rows = query.getAsJsonArray();
long total = db.query().table("users").where("active", true).count();
```

Grouping, joins and aggregation:

```java
db.query().table("users")
        .openParentheses().where("city", "Recife").orWhere("city", "Natal").closeParentheses()
        .where("age", ">", 25);                       // (city = ? OR city = ?) AND age > ?

db.query().table("users").select("users.id", "teams.title")
        .join("teams", "team_id", "id")              // INNER JOIN teams ON users.team_id = teams.id
        .leftJoin("profiles", "id", "user_id");

db.query().table("orders").select("status").groupBy("status").getAsJsonArray();
db.query().table("users").countDistinct("city");
```

`select`, `orderBy` and `groupBy` also accept simple expressions. They are checked and rendered again with every column name quoted:

```java
db.query().table("orders")
        .select("status", "count(*) AS total", "round(avg(price * quantity), 2) AS average")
        .groupBy("status")
        .orderBy("lower(status)", "ASC");
// SELECT "orders"."status", count(*) AS "total", round(avg("price" * "quantity"), 2) AS "average"
// FROM "orders" GROUP BY "orders"."status" ORDER BY lower("status") ASC
```

The rendered expression never contains a comment (`--`, `/*`) or a `;` outside quoted text: `- -1` is written `- -1`, not `--1`, and any rendering that would contain one is refused. An expression may only contain column names, numbers, single-quoted strings (without backslashes), parentheses, `+ - * / %` and calls to these functions: aggregates (`count`, `sum`, `avg`, `min`, `max`, `total`, `group_concat`, `string_agg`, `array_agg`, `bool_and`, `bool_or`, `every`, `stddev`, `variance`), text (`lower`, `upper`, `length`, `char_length`, `trim`, `substr`, `substring`, `replace`, `concat`, `left`, `right`, `lpad`, `rpad`, ...), numbers (`abs`, `round`, `ceil`, `floor`, `mod`, `power`, ...), `coalesce`, `nullif`, `ifnull`, `greatest`, `least` and dates (`date`, `datetime`, `strftime`, `date_trunc`, `to_char`, `date_format`, `year`, ..., `now`). The full list is in the `Query` Javadoc. Subqueries, `;`, comments, `CASE`, `CAST` and any other function (`pg_sleep`, `query_to_xml`, `sleep`, ...) throw `IllegalArgumentException`: write them with `selectRaw`, `orderByRaw` or `groupByRaw`.

Insert, update and delete:

```java
db.query().table("users").set("name", "Ana").set("age", 31)
        .tryExecuteInsert(keys -> { if (keys != null && keys.next()) System.out.println(keys.getLong(1)); });

long updated = db.query().table("users").set("name", "Ana Maria").where("id", 1).tryExecuteUpdate();
long deleted = db.query().table("users").where("id", 1).tryExecuteDelete();
```

Raw fragments are explicit and caller-controlled; use `?` for values inside them:

```java
db.query().table("users").whereRaw("LOWER(name) = LOWER(?)", "ANA");
db.query().table("users").where(CreatedClause.raw("age > ?", 18));
db.query().table("users").selectRaw("CASE WHEN age >= 18 THEN 'adult' ELSE 'minor' END AS band");
db.query().table("users").groupByRaw("CASE WHEN age >= 18 THEN 'adult' ELSE 'minor' END");
db.query().table("tickets").orderByRaw("CASE WHEN status = 'open' THEN 0 ELSE 1 END, id DESC");
```

Supported operators: `=`, `<>` (`!=`), `>`, `<`, `>=`, `<=`, `LIKE`, `NOT LIKE`, `IN`, `NOT IN`, `BETWEEN`, `IS`, `IS NULL`, `IS NOT NULL`, plus `ILIKE`, `NOT ILIKE`, `SIMILAR TO`, `~`, `~*`, `!~`, `!~*` (PostgreSQL), `REGEXP`, `RLIKE` (MySQL) and `GLOB`, `REGEXP`, `MATCH` (SQLite). Any other operator throws `IllegalArgumentException`. Details: [`docs/CLAUSE_RENDERING.md`](docs/CLAUSE_RENDERING.md).

## Models

Models are classes with **public** fields annotated with `@Column`, extending `Model` (or `ModelSerial`, which adds `id`, `created` and `updated`).

```java
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;

@Table("users")
public class User extends ModelSerial<User> {

    @Column(value = "name", notnull = true, varchar = 120, index = true)
    public String name;

    @Column(value = "email", unique = true)
    public String email;

    @Column("age")
    public Integer age;

    @Column(value = "password_hash", json = false)       // never exported by toJson()
    public String passwordHash;

    public User() { }

    public User(Database database) { super(database); }
}
```

Main `@Column` attributes:

| Attribute | Meaning |
|---|---|
| `value` | Column name in the database. |
| `name` | Property name used in JSON (defaults to `value`). |
| `primary`, `serial` | Primary key / auto-generated key. |
| `notnull`, `unique`, `varchar`, `text` | Schema and validation hints (`varchar` of `0` or less means the default size, 255). |
| `numeric`, `decimal` | Store a `Double` as `DECIMAL(numeric, decimal)`: total digits and digits after the point. Without them `Double` and `Float` use `DOUBLE PRECISION`. |
| `defaultValue` | `DEFAULT` expression of the column. `insert()` leaves a `null` field out so the default applies (on SQLite call `refresh()` to read it back). |
| `index`, `indexName` | Create an index during migration. |
| `oldValue` | Previous column name: migration renames it and keeps the data. |
| `insert`, `update`, `select`, `fill`, `json`, `migration`, `validate` | Turn the column off for that operation. |
| `listType` | Element type of a `List` field (stored as JSON text). |
| `foreign`, `key`, `foreignKey`, `join`, `onDelete` | Foreign keys and automatic `INNER JOIN` (in SELECT statements only). |

Supported field types: `String`, `Integer`/`int`, `Long`, `Double`, `Float`, `Short`, `Byte`, `Boolean`, `Character`, `java.sql.Date`, `Timestamp`, `Time`, `java.util.Date`, `JsonObject`, `JsonArray`, enums, arrays and `List` (stored as JSON text) and nested models. A nested model whose `@Column` names a model class in `foreignKey` (or a table in `foreign`/`key`) is a reference: it is stored as the id and loaded when the owner is read; an array or list of references is stored as a JSON array of ids (`[1, 2]`, without a foreign key constraint, which cannot check a JSON array). Any other nested model is stored as JSON text and comes back with every column, `id`, `created` and `updated` included. The referenced rows are loaded after the rows that refer to them, together: one `WHERE id IN (...)` query per model class and level, so a list does not run one query per row, and a model read twice in the same load is the same object, so references that form a cycle (a row that is its own parent) end there and long chains are read without recursion. A reference to a row that does not exist becomes a model with only its id, so saving the owner keeps the column value. Models stored as JSON may be nested up to 255 levels; deeper ones throw `IllegalArgumentException` when converted to JSON or saved. A `char` field never set is stored as `NULL`. With `foreignOnlyObject = true` (the default), `Model.set` ignores a reference given as a plain id (`"team_id": 2`) and needs an object (`{"id": 2}`); with `false`, a plain id loads that row, also in arrays and lists. Binary data is declared as `byte[]`, `Byte[]` or `List<Byte>` (BLOB/BYTEA, Base64 in JSON). `java.sql.Blob` fields are not supported: migrating, saving, querying or exporting such a model throws `IllegalArgumentException`.

Dates the database returns as text (SQLite keeps `DEFAULT CURRENT_TIMESTAMP`, `CURRENT_DATE` and `CURRENT_TIME` as text, and other programs may write text too) are read in any of the JSON date formats, in the local time zone. SQLite's `CURRENT_TIMESTAMP` is in UTC, so use `DEFAULT (datetime('now', 'localtime'))` when the column should hold local time.

In JSON, dates use `yyyy-MM-dd'T'HH:mm:ss.SSS` and `Time` uses `HH:mm:ss` (`HH:mm` is also accepted when reading). JSON query results (`executeAsJson`, `getAsJsonArray`) return binary columns as Base64. Enums and `java.util.Date` can be passed straight to `where(...)` and raw SQL parameters: they are bound as `name()` and as a `TIMESTAMP`.

### CRUD

```java
User user = new User(db);
user.name = "Ana";
user.email = "ana@example.com";
user.tryInsert();                       // user.id, created and updated are filled
user.age = 31;
user.tryUpdate();                       // or user.tryUpdate("age") for some columns
user.trySave();                         // update, or insert when no row was updated
user.tryRefresh();                      // reload from the database
user.tryDelete();
```

### Querying models

```java
ModelList<User> adults = db.query(User.class)
        .where("age", ">=", 18)
        .orderByAsc("name")
        .limit(10)
        .tryGet();

User first = db.query(User.class).where("email", "ana@example.com").tryFirst();   // null when not found
User byId = db.query(User.class).tryGet(1L);
long total = db.query(User.class).tryCount();

Long[] ids = adults.getIds();
JsonArray json = adults.toJson();       // adults.toJson("id", "name") for some columns
```

Set `Model.DEFAULT_DATABASE = db` to let `new User()` and `Model.query(User.class)` use a default connection.

### JSON

```java
User user = new User().set(JsonParser.parseString("{\"name\":\"Ana\",\"age\":31}").getAsJsonObject());
JsonObject json = user.toJson();        // {"name":"Ana","email":null,"age":31,"id":null,...}
String pretty = user.toJsonString(true);
JsonObject some = user.toJson("name", "age");
```

`set(json)` ignores columns with `fill = false`; `toJson()` skips columns with `json = false` (`toJson(true)` forces them).

## Queries from JSON

`QueryModel.query(JsonObject)` turns a JSON document into a model query, which is handy for HTTP APIs: the client sends the JSON, the server runs it.

```java
JsonObject request = JsonParser.parseString(body).getAsJsonObject();
ModelList<User> users = db.query(User.class).query(request).tryGet();
JsonArray rows = db.query(User.class).query(request).getAsJsonArray();   // rows as JSON, only the selected columns
```

A complete request:

```json
{
  "select":   ["id", "name", "email"],
  "where": {
    "active": true,
    "age":    {">=": 18, "<": 65},
    "city":   ["Recife", "Natal"],
    "or": [
      {"email": {"null": true}},
      {"name":  {"like": "A%"}}
    ]
  },
  "orderBy":  ["-age", "name"],
  "page":     2,
  "pageSize": 20
}
```

```sql
SELECT id, name, email FROM users
WHERE (active = ? AND (age >= ? AND age < ?) AND city IN (?, ?) AND (email IS NULL OR name LIKE ?))
ORDER BY age DESC, name ASC LIMIT 20 OFFSET 20
```

### Keys

| Key | Value | Example |
|---|---|---|
| `select` | A column or an array of columns. Without it, every selectable column of the model is returned. | `"select": ["id", "name"]` |
| `where` | A condition object, or an array of condition objects that must all match (see below). | `"where": {"active": true}` |
| `orderBy` | A column (ascending), `"-column"` (descending), `{"column": "asc"\|"desc"}`, or an array mixing them. | `"orderBy": ["-age", "name"]` |
| `groupBy` | A column or an array of columns. Only grouped columns are then selected (those of `select` that are grouped, or all of them) and ordered, as every database but SQLite requires. | `"groupBy": "city"` |
| `limit`, `offset` | Whole numbers (0 or more), as numbers or digits. | `"limit": 20, "offset": 40` |
| `page`, `pageSize` | Pages start at 1; they replace `limit` and `offset`. | `"page": 3, "pageSize": 20` |
| `join` | A join object or an array of them (see below). | `"join": {"table": "teams", "on": {"team_id": "id"}}` |

Key names ignore case, `_` and `-` (`order_by`, `page-size`). Columns are named by their column name, or by the JSON name of `@Column(name = ...)`.

### Conditions

Every entry of a condition object must match (`AND`):

| Entry | Meaning | SQL |
|---|---|---|
| `"name": "Ana"` | equal | `name = ?` |
| `"email": null` | no value | `email IS NULL` |
| `"city": ["Recife", "Natal"]` | one of the values | `city IN (?, ?)` (an empty array matches nothing) |
| `"age": {">=": 18}` | operator | `age >= ?` |
| `"age": {">": 20, "<": 40}` | several operators, all must match | `(age > ? AND age < ?)` |
| `"age": {"between": [20, 35]}` | range | `age BETWEEN ? AND ?` |
| `"city": {"in": ["Recife"]}`, `{"not in": [...]}` | list operators | `city IN (?)`, `city NOT IN (?)` |
| `"email": {"null": true}` / `{"null": false}` | `NULL` test | `email IS NULL` / `email IS NOT NULL` |
| `"or": [{...}, {...}]` | any of the conditions | `(... OR ...)` |
| `"or": {"city": "Natal", "age": {"<": 18}}` | any of the entries | `(city = ? OR age < ?)` |
| `"and": [{...}, {...}]` | all of the conditions (to nest inside an `or`) | `(... AND ...)` |

Operators: `=`, `!=` (or `<>`), `>`, `>=`, `<`, `<=`, `like`, `not like`, `in`, `not in`, `between`, plus `ilike`/`not ilike` on PostgreSQL and `glob` on SQLite. They ignore case. `like`-style operators only apply to columns stored as text. Regular expressions (`~`, `similar to`, `regexp`, `rlike`) and `match` are not available in JSON queries, because a malformed pattern aborts the query or the database needs an extension; the query builder still has them. Values are converted to the field type (dates as in the JSON of the models) and always bound as parameters. A field that holds a whole list (an array or `List` field) compares an array value as one value: `"tags": ["red", "blue"]`.

Groups nest freely. People from Recife under 40, or named Elisa:

```json
{"where": {"or": [{"city": "Recife", "age": {"<": 40}}, {"name": "Elisa"}]}}
```

### Joins

```json
"join": [
  {"table": "teams",  "type": "left", "on": {"team_id": "id"}},
  {"table": "badges", "on": {"teams.id": "team_id"}}
]
```

`type` is `inner` (the default), `left` or `right`. In `on`, each key is a column of the model (or `table.column` of a table joined before) and each value is a column of the joined table; several pairs must all match. Only these tables can be joined, so a client cannot reach unrelated tables:

- tables the model references through a foreign key (`foreign`/`key` or `foreignKey` on `@Column`);
- tables allowed in code with `allowJsonJoins`.

```java
db.query(User.class)
        .allowJsonJoins("teams", "badges")     // or allowJsonJoins(Team.class, Badge.class)
        .query(request);
```

### What is left out

The JSON is client input. It can only name selectable columns of the model (`select = true`) and the tables above; expressions such as `count(*)` or `lower(name)` are never accepted. Whatever cannot be applied is left out, the rest of the query still runs, and a warning names the problem on the standard error stream (`LogDatabase.warn`):

```text
[UniversalJDBC] WARNING: JSON query on users: unknown column "nmae" in where (ignored)
[UniversalJDBC] WARNING: JSON query on users: limit must be a whole number of at least 0, not "abc" (ignored)
```

This covers unknown keys and columns, operators the database does not accept, values that do not fit the field type, a `between` without two values, `page` without `pageSize`, invalid directions and joins that are not allowed. Note that a filter left out does not restrict the rows, so check the warnings while developing a client.

So that no client input can make the query fail or exhaust the server, these are left out too, with a warning:

| Limit | Value |
|---|---|
| Levels of `and`/`or` groups | 32 |
| Conditions in one query (the rest are left out) | 500 |
| Values in one list (`in`, `not in`, an array of values) | 1000 |
| Length of a `like`/`glob` pattern | 10 000 characters |
| Text values with a NUL character | refused (PostgreSQL cannot store them) |
| Dates | years 1 to 9999 (also in `Model.set`) |
| `page` x `pageSize` | must fit a `long` |


The same formats are available one part at a time: `where(JsonObject)`, `orderBy(JsonObject)`, `select(JsonArray)` and `limit(max, JsonObject)`, which applies `limit`/`offset` or `page`/`pageSize` but never returns more than `max` rows (the page size is capped before the offset is computed, so page 2 starts right after page 1).

## Listeners

Global listeners receive the lifecycle of every instance of a model class. Extend `ModelListenerAdapter` and override what you need:

```java
ModelListenerAdapter<User> listener = new ModelListenerAdapter<User>() {
    @Override
    public void onInsert(User model) {          // before INSERT: changes are persisted
        model.name = model.name.trim();
    }

    @Override
    public void afterUpdate(User model, String[] columns) {
        System.out.println("Updated " + model.id + " " + Arrays.toString(columns));
    }
};
Model.addListener(User.class, listener);
// ...
Model.removeListener(User.class, listener);
```

Available callbacks: `onInsert`/`afterInsert`, `onUpdate`/`afterUpdate`, `onDelete`/`afterDelete` (only when a row was deleted), `onSelect`/`afterSelect`, `onRefresh`/`afterRefresh`. A model can also override the same hooks without arguments (`public void onInsert()`); instance hooks run before global listeners. An exception thrown in `onInsert` aborts the insert. Listeners run on a copy of the list and outside any lock: a listener may use any database (also a `SynchronizedDatabase` that another thread holds in a transaction) and may add or remove listeners, which applies from the next event. `afterSelect` runs once the references of the rows read are loaded.

## Validation

`validate()` returns `null` when the model is valid, or a JSON object with the errors of each column:

```java
@Table("accounts")
public class Account extends ModelSerial<Account> {

    @Column(value = "email", notnull = true, unique = true)
    @ValidationString(regexp = "^[^@\\s]+@[^@\\s]+$")
    public String email;

    @Column("username")
    @ValidationString(min = 3, max = 20)
    public String username;

    @Column("age")
    @ValidationInteger(min = 18, max = 120)
    public Integer age;

    @Column("quota")
    @ValidationLong(maxVolume = "10m")                 // k, m, g suffixes = 1024^n
    public Long quota;

    @Column("code")
    @ValidationCustom(EvenLength.class)                // implements Validation
    public String code;

    @Override
    public void onValidateColumn(Column column, Object value, Validator validator) {
        if ("username".equals(column.value()) && "root".equals(value)) {
            validator.addInvalid(99, "Reserved username");
        }
    }
}

JsonObject errors = account.validate();                // or account.validate("email", "age")
// {"age":[{"message":"Min value 18","meta":18,"code":10}]}
System.out.println(account.validateToString());
```

Annotations: `@ValidationString(min, max, regexp, value)`, `@ValidationInteger`, `@ValidationLong` (also `minVolume`/`maxVolume`), `@ValidationDouble`, `@ValidationCharacter`, `@ValidationBoolean`, `@ValidationCustom`. `@Column(notnull, varchar, unique, foreign + notnull)` are validated too; `unique` queries the database. Array and `List` values are validated element by element. Error codes are constants in `Invalid` (`CODE_REQUIRED = 1`, `CODE_MAX_STRING = 2`, `CODE_UNIQUE = 3`, `CODE_FOREIGN_KEY = 4`, `CODE_MIN_VALUE = 10`, `CODE_MAX_VALUE = 11`, `CODE_INVALID_VALUE = 12`, `CODE_MIN_LENGTH = 14`, `CODE_MAX_LENGTH = 15`). Global rules can be added to `Validator.VALIDATIONS`.

## Transactions

Connections are opened with auto-commit off; outside a transaction every statement is committed on its own. `executeTransaction` groups statements: everything is committed when the block returns and rolled back when it throws.

```java
db.executeTransaction(tx -> {
    tx.tryExecuteUpdate("UPDATE accounts SET balance = balance - ? WHERE id = ?", 30, 1);
    tx.tryExecuteUpdate("UPDATE accounts SET balance = balance + ? WHERE id = ?", 30, 2);
});                                                    // throws the original exception after rollback

db.executeTransaction(tx -> {
    tx.tryExecuteUpdate("INSERT INTO audit_log (message) VALUES (?)", "transfer");
    tx.query().table("accounts").set("blocked", true).where("id", 1).tryExecuteUpdate();
}, error -> System.out.println("Rolled back: " + error.getMessage()));   // never throws
```

If the connection drops inside the block, the statement is not repeated on a new connection (the database rolled the transaction back, so the rest would be saved without the part before): `executeTransaction` throws an `SQLException` saying so, and nothing of the block is saved. A connection lost before the block starts is opened again first, and statements outside a transaction keep reconnecting as before.

Model operations (`insert`, `update`, `delete`, `save`) and nested `executeTransaction` calls inside the block join the outer transaction, so they are committed or rolled back together with it:

```java
db.executeTransaction(tx -> {
    User user = new User(tx);
    user.name = "Ana";
    user.tryInsert();                                   // joins the transaction
    tx.tryExecuteUpdate("INSERT INTO audit_log (message) VALUES (?)", "user created");
});
```

## Threads and connection pools

A `Database` holds one JDBC connection and is not thread-safe. Wrap it to share it between threads:

```java
SynchronizedDatabase shared = new SynchronizedDatabase(new PostgreSQL("localhost", 5432, "user", "password", "mydatabase"));
shared.tryConnect();
```

`PoolDatabase` opens a fixed number of connections up front and hands them out in round-robin order. `PoolDynamicDatabase` grows on demand up to `max`, shares the least-used connection when full and closes idle connections above `min`.

Do not use a borrowed connection after `releaseDatabase`. The pool closes the connections it removes with `disconnect()`, so a statement on one of them (from a model that kept it, or from another borrower after it was released twice) fails with SQL state `08003` instead of opening a connection outside the pool that nobody would close.

```java
PoolDatabase pool = new PoolDatabase("app-pool", 5, config);
SynchronizedDatabase db = pool.getNextDatabase();

PoolDynamicDatabase dynamic = new PoolDynamicDatabase("app-dynamic", 2, 10, config);
SynchronizedDatabase borrowed = dynamic.allocateNextDatabase();
try {
    borrowed.executeAsJson("SELECT 1");
} finally {
    dynamic.releaseDatabase(borrowed);
}
```

## Migrations and seeders

```java
Migration.migrate(db, User.class, Team.class);        // create tables / rename, retype, re-flag, add, drop columns / indexes
Migration.migrate(db, true, false, User.class);       // everything except dropping columns
Migration.migrate(db, false, false, User.class);      // only create missing tables
Migration.recreate(db, User.class);                   // DROP + CREATE (data is lost)
Migration.drop(db, User.class);
```

The models can be listed in any order: `migrate` creates referenced tables first (`foreignKey`/`foreign` on `@Column`) and `drop` drops them last, all in one schema change (`Migration.sortByDependencies(list)` returns that order). A reference to the model's own table is ignored, and models that reference each other keep the given order (SQLite can still drop them, because foreign keys are suspended during the drop).

`db.migrate(User.class)` returns a `migration.Table` to inspect before applying: `getNonExistentColumns()`, `getDeletedColumns()`, `getRenamedColumns()`, `getChangedColumns()`, `getChangedFlagColumns()`, `getChangedForeignKeys()`, `getAlterColumnsQuery()`, `getChangeTypeQuery()`, `getChangeFlagsQueries()`, `getDropColumnsQuery()`, `getIndexColumnsQuery()`, `getRemovedIndexes()`, `getDropRemovedIndexesQueries()`. `table.update(create, add, drop)` returns `'C'` when the table was created, `'A'` when it already existed (pending changes are applied according to `add`/`drop`) and `'0'` when it does not exist and `create` is `false`. With `add`, the steps run in this order: rename columns, change types, change `NOT NULL`/`UNIQUE`/`DEFAULT`, add columns, create indexes, drop removed indexes. When a field loses `index = true`, the index the migration created for it (`index_<table>_<column>`, also under the old name of a renamed column) is dropped; indexes created by hand or with a custom `indexName`, unique indexes and the primary key are never touched, and a column the model still indexes keeps its old index after a rename or a new `indexName`. `Migration.migrate` refuses a class without `@Table` with an `IllegalArgumentException` before running anything (`db.migrate(...)` returns `null` for it). `getChangedForeignKeys()` lists the columns whose foreign key in the database differs from the model (referenced table or column, `ON DELETE`/`ON UPDATE`, a key added or removed); these changes are only reported, never applied automatically.

**Type changes.** When the type a field generates differs from the type declared in the database (an `Integer` field that becomes `Long`, a `String` that becomes `Integer`, `varchar = 20` that becomes `varchar = 80`, `Double` columns created as `NUMERIC` by older versions), the migration changes the column and keeps the data:

| Engine | How | Notes |
|---|---|---|
| PostgreSQL | `ALTER COLUMN ... TYPE ... USING col::type` | Character targets use the assignment cast, so a value that does not fit makes the migration fail instead of being truncated. |
| MySQL | `MODIFY COLUMN` with the type, `NOT NULL` and default of the model | MySQL commits DDL immediately, so a failure is not rolled back. |
| SQLite | Table rebuild (new table, copy rows, drop, rename) | Keeps primary key and `AUTOINCREMENT` sequence, `NOT NULL`, defaults, `UNIQUE`, foreign keys, indexes and triggers. Tables with `CHECK`, `COLLATE` or generated columns are refused with an error. Only a change of type affinity counts, since SQLite ignores `VARCHAR` lengths and `INTEGER`/`BIGINT` differences. |

**NOT NULL, UNIQUE and DEFAULT.** When `notnull`, `unique` or `defaultValue` of an existing column changes in the model (added, changed or removed), the migration applies it to the column and keeps the rows. All changes of a table run together; if the rows break the new rule (a `NULL` in a column that becomes `NOT NULL`, repeated values in one that becomes `UNIQUE`) the migration fails and, on PostgreSQL and SQLite, the table is left as it was. Defaults are compared as SQL, ignoring how each engine writes them back (`'a'::character varying`, `('-1'::integer)`, `now()`, unquoted MySQL strings, `1` for `true`), so migrating the same model again changes nothing.

| Engine | How |
|---|---|
| PostgreSQL | `ALTER COLUMN ... SET/DROP NOT NULL`, `SET/DROP DEFAULT`; `ADD CONSTRAINT <table>_<column>_key UNIQUE`, or dropping the existing unique constraint or index. |
| MySQL | `MODIFY COLUMN` with the type, `NOT NULL` and default of the model; `ADD CONSTRAINT ... UNIQUE` or `DROP INDEX` (not rolled back on failure). |
| SQLite | A unique index is created or dropped directly; `NOT NULL`, `DEFAULT` and a `UNIQUE` declared with the table use the table rebuild described above. |

Dropping columns removed from a model (`drop = true`) uses quoted names and runs in one transaction. On SQLite, a column that is indexed, unique, part of a foreign key or of the primary key is dropped with the same table rebuild; indexes and constraints of the other columns are kept.

The types are read from each engine's catalog and compared conservatively: synonyms (`int4` and `INTEGER`, `DATETIME` and `TIMESTAMP`) are equal, primary keys and serial columns are never changed, and types the comparison does not know (`jsonb`, `uuid`, `unsigned` columns) are left alone. On PostgreSQL and SQLite all type changes of a table run in one transaction, and a failed conversion stops the migration before new columns are added.

Tables can also be built by hand:

```java
github.alexozk.database.migration.Table table = db.table("products");
table.serialID();
table.string("name", 80).notnull();
table.decimal("price", 10, 2);
table.booleano("active").defaultValue("true");
table.datetime("created");
table.create();
String backup = table.getInsertSql();                 // INSERT statement with every row
```

A model that implements `Seeder` receives `onCreateTable(Database)` right after its table is created. `SeederUtil.json(...)` inserts rows from JSON (a `JsonArray` for one model, or `{"table_name": [...]}` for several models, from a `JsonObject`, `File` or `InputStream`). With several models, parents are seeded before children whatever the order of the JSON keys. Every call runs in one transaction: when one row fails, `json(...)` returns `false` and no row is kept. An `id` given in a row is kept, so other rows can point at it (`{"teams": [{"id": 10, ...}], "users": [{"team_id": 10, ...}]}`); rows without `id` get a generated one, and on PostgreSQL the sequence is moved past the seeded ids (`db.syncSequence(table, column)`). A value that cannot be converted to its field type (text in a number field, for example) is stored as `NULL` and reported on the terminal:

```text
[UniversalJDBC] WARNING: seed of users, row 0, column "team_id": the value "abc" is not a valid Long, so NULL is stored instead
```

## Logging

```java
LogDatabase.enable();     // print errors swallowed by the non-try methods
LogDatabase.disable();    // (warnings about seed data are always printed: LogDatabase.warn)

db.setDebugger(true);                     // print every SQL statement this connection runs
Database.FORCE_DEBUGGER = true;           // ... for every connection
Database.DEFAULT_LISTENER = (sql, database) -> log.debug(database.getName() + ": " + sql);
```

The text of a statement (the SQL followed by its parameters) is only built when the debugger is on or a listener is set.

## Running the tests

The tests are plain Java classes with a `main` method (no framework) in [`test/github/alexozk/database`](test/github/alexozk/database). [`RunAllTest`](test/github/alexozk/database/RunAllTest.java) runs every suite and prints one line per suite, with the failed checks under a failing suite:

```text
UniversalJDBC test suite - Java 21.0.13.1 - 88 suites
----------------------------------------------------------------------------------------
[ 1/88] github.alexozk.database.DialectTest ............................ PASS    0.4 s
[ 2/88] github.alexozk.database.ClauseRenderingTest .................... PASS    0.1 s
...
[37/88] github.alexozk.database.PoolReleaseTest ........................ PASS    0.2 s
[38/88] github.alexozk.database.ReconnectCounterTest ................... PASS    0.1 s
[39/88] github.alexozk.database.SecurityAuditTest ...................... PASS    0.6 s
...
[87/88] github.alexozk.database.SecurityAuditTest mysql ................ SKIP    0.0 s  (MySQL suites are opt-in: add -Dtests.mysql=true)
[88/88] github.alexozk.database.KnownBugsTest .......................... PASS    0.0 s
----------------------------------------------------------------------------------------
Suites: 88 | PASS: 65 | FAIL: 0 | SKIP: 23 | Checks: 4374 | Time: 59.6 s
```

In NetBeans, open `RunAllTest.java` and use **Run File** (Shift+F6). From a terminal:

```bash
# Linux / macOS
mkdir -p build/classes build/test/classes
javac -encoding UTF-8 --release 17 -cp "lib/*" -d build/classes $(find src -name "*.java")
javac -encoding UTF-8 --release 17 -cp "build/classes:lib/*" -d build/test/classes $(find test -name "*.java")
java -cp "build/classes:build/test/classes:lib/*" github.alexozk.database.RunAllTest
```

```powershell
# Windows (PowerShell)
New-Item -ItemType Directory -Force build/classes, build/test/classes | Out-Null
javac -encoding UTF-8 --release 17 -cp "lib/*" -d build/classes @(Get-ChildItem src -Recurse -Filter *.java | ForEach-Object FullName)
javac -encoding UTF-8 --release 17 -cp "build/classes;lib/*" -d build/test/classes @(Get-ChildItem test -Recurse -Filter *.java | ForEach-Object FullName)
java -cp "build/classes;build/test/classes;lib/*" github.alexozk.database.RunAllTest
```

Options: `-v` prints the full output of every suite, and any other argument filters suites by name (`RunAllTest model sqlite`). The exit code is `0` only when no suite failed, so NetBeans shows `BUILD FAILED` when any suite fails.

The MySQL suites are opt-in. Three ways to run them:

- `-Dtests.mysql=true` with `-Dtests.mysql.host`, `.port`, `.user`, `.password` and `.database` (defaults `localhost:3306`, `root`, empty password, `test`).
- [`MySQLRunAllTest`](test/github/alexozk/database/MySQLRunAllTest.java) (**Run File** in NetBeans, no VM options) against a container started with `docker run -d --name ujdbc-mysql -p 33306:3306 -e MYSQL_ROOT_PASSWORD=root mysql:8.4`. It creates the `test` database and writes the output to `build/mysql-tests/runall-mysql.txt`.
- [`scripts/run-mysql-tests.ps1`](scripts/run-mysql-tests.ps1): only Docker is needed. It starts MySQL and a JDK container that compiles the project and runs the suites (`powershell -ExecutionPolicy Bypass -File scripts\run-mysql-tests.ps1`).

On Java 22 or newer the SQLite driver prints `WARNING: A restricted method in java.lang.System has been called` because it loads a native library. It is harmless; add `--enable-native-access=ALL-UNNAMED` to the VM options (NetBeans: **Project Properties → Run → VM Options**) to silence it.

| Suite | What it covers |
|---|---|
| `DialectTest` | DDL types, identifier quoting and operator whitelists of the three dialects. |
| `ClauseRenderingTest` | SQL rendering of every clause in the three dialects + SQLite execution. |
| `DatabaseApiTest` | Factories, JSON results, metadata, SQL files, errors and auto-reconnect. |
| `SQLiteIntegrationTest`, `SQLiteMigrationTest` | Query builder and migration lifecycle on SQLite. |
| `MigrationSchemaTest` | Fluent `Table` builder, `update()` codes, column evolution, data export, seeders. |
| `SqlInjectionTest` | Injection payloads in values, identifiers, operators, joins, expressions and DDL. |
| `ModelCrudTest` | Insert, update, refresh, delete, save, model queries and `ModelList`. |
| `ModelJsonCastTest` | JSON ⇄ model ⇄ SQL conversion of every supported field type. |
| `ModelListenerTest` | Instance hooks and global listeners (order, scope, removal). |
| `QueryModelJsonTest` | `QueryModel.query(JsonObject)`: values, IN, NULL, every operator, `and`/`or` groups, arrays of conditions, order, group, limit/offset and page/pageSize, joins, and the client-input rules (only model columns and allowed tables, values bound, everything else left out with a warning). |
| `ValidationTest` | Validation annotations, custom rules, `unique` and error JSON. |
| `TransactionTest` | Commit, rollback, error callback, checked from a second connection. |
| `PoolDatabaseTest` | Round-robin pool and dynamic pool growth/shrink. |
| `ConcurrencyStressTest` | Concurrent writers/readers on a `SynchronizedDatabase` and pooled readers. |
| `QueryDifferentialTest` | Hundreds of random WHERE / ORDER BY / LIMIT / OFFSET / UPDATE / DELETE queries compared with an in-memory oracle that applies SQL semantics (`-Dtests.seed` changes the random seed). |
| `TypeRoundTripTest` | Every field type with edge values (extremes, NULL, unicode, binary, pre-1970 dates) through insert, select, update, `where` and JSON. |
| `ModelBehaviourTest` | README promises for models: save/refresh, partial update, foreign and nested models, defaults, database-backed validation, `ModelList`, models in transactions. |
| `SchemaAndExportTest` | Keyword and camelCase identifiers, idempotent migrations, adding columns to tables with data, `getAsInsertSql()` backup and restore. |
| `MigrationTypeChangeTest` | Type changes and column drops: no false positives for any field type, `NUMERIC` doubles upgrade, conversions with data, atomic failure, rename plus type change, dropping indexed/unique/keyword/camelCase columns at once, SQLite rebuild that keeps keys, constraints, indexes, triggers and the sequence. |
| `SqlInjectionFuzzTest` | About 70 hostile values, 45 hostile identifiers and 50 hostile expressions sent through every entry point (values, columns, tables, aliases, ORDER/GROUP BY, joins, operators, JSON queries, models, export, DDL generators, metadata helpers) with a secret row and a canary table as oracles: leaks, damage, sleeps, a leaked database user and SQL reaching the database are reported per entry point. Also checks that the allowed expressions (`count(*)`, `sum(age * 2)`, `lower(name)`, ...) still return the right values. MySQL variant with `-Dtests.mysql=true`. |
| `ConnectionRobustnessTest` | Recovery after every kind of failed statement (including failed metadata reads), no lock left behind, sentinels of the non-throwing API, SQL scripts, read-only mode, reconnect, pools under concurrent transfers. |
| `ModelEdgeTest` | `Byte` fields, binary data as `byte[]`, `Byte[]` and `List<Byte>`, refused `java.sql.Blob` fields, booleans from text and JSON, numbers read from TEXT columns and JSON strings (exact, no wrapping), dates and times from JSON (strict), foreign models from JSON (`foreignOnlyObject`, `foreignInsert`, `foreignUpdate`), nested JSON columns, list fields in JSON filters, models in `HashSet`, `ModelList` helpers, the listener adapter, seeders and the non-throwing methods when the table is gone. |
| `ValidationEdgeTest` | Nested model validation, every element of arrays and lists, foreign keys checked against the database, `double`/`char` value lists and ranges, sizes with units (`"2MB"`), the validator seen from a custom rule, `Invalid`. |
| `QueryExtrasTest` | Every LEFT/RIGHT/INNER join overload and join type spelling, `SELECT DISTINCT`, `buildRawQuery`/`buildRaw`, `parseColumn`, `GROUP BY` position, `setDatabase`, editing a `CreatedClause`, generated keys as JSON. |
| `MigrationApiTest` | The hand-written `Table`/`Column` builders: CREATE TABLE text, foreign keys that really cascade, indexes, NOT NULL read back, column flags, foreign keys read back by `getColumns` and changes reported by `getChangedForeignKeys()`, and the MySQL DDL checked as text (ADD/DROP/RENAME COLUMN, types from JDBC metadata). |
| `DatabaseWrapperTest` | `SynchronizedDatabase` passes every setting and operation to the wrapped database and loses no row under concurrency; JSON configuration, timeouts, listener and debugger; the non-throwing methods with an unreachable server or a closed connection. |
| `MigrationScenarioTest` | A table evolving through several model versions with rows (columns added at once, rename, rename + retype, drop), idempotent migrations, NOT NULL/UNIQUE/DEFAULT/index changes on existing columns, foreign keys through table rebuilds, order of tables when creating, dropping and seeding, seeders, `update()` result codes. |
| `MigrationFlagsTest` | NOT NULL, UNIQUE and DEFAULT added, changed and removed on existing columns with rows (other indexes and rows kept, nothing left behind by the SQLite rebuild), changes the rows break rolled back as a whole, defaults in every form read back without false changes, type and flags changed together, indexes removed from the model (hand-made and custom-named indexes kept, renamed columns), `sortByDependencies` (chains, unrelated models, self references, cycles, duplicates), atomic seeds with explicit ids and sequences that continue after them, the warning for values of the wrong type, dropping tables that reference each other. |
| `GeneralAreasTest` | Transactions started from a model, parameterized statements without results, `cutOffStringLength`, `selectAs`, parentheses in WHERE, creating and dropping databases, sequences. |
| `HelpersAndConversionsTest` | Dates and times in every text format, epoch numbers of any numeric type and JSON, dates SQLite stores as text (`CURRENT_TIMESTAMP`, `CURRENT_DATE`, `CURRENT_TIME`), `@ValidationLong` limits, value lists and sizes, `@ValidationCustom` rules that fail, `byte[]`/`Byte[]`/`List<Byte>` read from a `Blob`, text or a number, `ModelList` (constructors, typed arrays, columns, JSON, `set`, `save`, `delete`), `Model.create`, `Table.serial`, `Table.setDatabase`, `PoolDynamicDatabase.setName`, `Database.setCon`. |
| `SynchronizedMigrationTest` | Migrations through `SynchronizedDatabase` (type change with the SQLite rebuild, rename, new column, NOT NULL/UNIQUE/DEFAULT, dropped indexed column, removed index), the statements it passes on, `Migration.drop/recreate`, seeds with explicit ids and sequences, creating and dropping databases, configuration (`setJsonConfig`, `setJdbc`, `setCon`, `getConnectProps`, `setDefaultDatabase`),, a migration while other threads write through the same wrapper, and a check that every method a driver overrides is passed on by the wrapper. |
| `MaliciousInputTest` | What a hostile client or a hostile situation can do: JSON paging that overflows, nesting 3000 levels deep, thousands of conditions and values, huge patterns, operators that do not fit the column, regular expressions, NUL characters, dates out of range, `groupBy` with other columns, cycles in `toJson`, `first()` on a failing query, listeners that change the listeners or write through a `SynchronizedDatabase` in a transaction, a connection dropped inside a transaction, NOT NULL over existing NULLs and the Turkish locale. MySQL variant with `-Dtests.mysql=true`. |
| `BruteForceTest` | Thousands of random JSON queries and random model bodies (seeded: `-Dtests.brute.seed`, `-Dtests.brute.cases`), a random walk through six versions of a schema with data, 16 threads on a `SynchronizedDatabase` with transactions rolled back, 8 threads on a `PoolDatabase`, a 5 MB text and 20 000 rows in one transaction. MySQL variant with `-Dtests.mysql=true`. |
| `NestedModelTest` | Models inside models: references saved as ids (arrays and lists as arrays of ids), models stored as JSON at every level, `foreignInsert`/`foreignUpdate`, `set(JSON)`, references to missing rows, cycles and chains of 2000 rows without stack overflow, one query per level instead of per row, nesting limits, `join = true`, and arrays and lists of every supported type. MySQL variant with `-Dtests.mysql=true`. |
| `ConnectionListTest` | `Database.CONNECTIONS`: listed once while open, removed on disconnect or failed connection, wrappers listed in place of the wrapped database (also across reconnections), pools, and 16 threads opening and closing connections. MySQL variant with `-Dtests.mysql=true`. |
| `SecurityAuditTest` | Security audit: checked expressions never render a comment or `;` (3000 generated expressions); host and database names cannot add JDBC URL properties (parsed with each driver's own parser); `getAsInsertSql` loads back exactly (quotes, backslashes, line breaks, `standard_conforming_strings = off`, NaN and infinities, TIME/timestamp/timestamptz in another time zone); 1500 random JSON filters against an in-memory evaluation, combined with the application's own filter; hidden columns in 9 spellings and in JSON joins; empty IN lists; update/delete without primary key; reserved words; read-only kept on reconnection; bundled driver versions against their CVEs. MySQL variant with `-Dtests.mysql=true`. |
| `ReconnectCounterTest` | Automatic reconnection counters: every kind of statement and transactions count; failed attempts count as attempts only; explicit connect and `resetAutoReconnectCounters()` zero them, a reconnection does not; `tryReconnect()` by hand, `disconnect()`, auto-reconnect off and a connection lost inside a transaction count nothing; wrappers, pools, `Database.CONNECTIONS`, sessions ended on the server and 8 threads. MySQL variant with `-Dtests.mysql=true`. |
| `PoolReleaseTest` | A connection closed with `disconnect()` is reopened only by `connect()` (every kind of statement, `tryReconnect`, wrappers); connections used after `releaseDatabase` or released twice fail without opening sessions outside the pool (counted on the server on PostgreSQL); lost connections still reconnect; a connection whose setup fails is closed; 16 threads using a pool correctly and incorrectly. MySQL variant with `-Dtests.mysql=true`. |
| `PostgreSQL*Test` and every suite followed by `postgres` | The same scenarios on a real PostgreSQL (`localhost:5432`, user/password `postgres`, database `chatgpt`); skipped when the server is down. Use `-Dtests.pg.host`, `-Dtests.pg.port`, `-Dtests.pg.user`, `-Dtests.pg.password` and `-Dtests.pg.database` to point elsewhere. |
| `MySQLMigrationTest` and every suite followed by `mysql` | The same scenarios on MySQL, with the settings above; skipped unless `-Dtests.mysql=true` (or `MySQLRunAllTest`). |
| `KnownBugsTest` | Regression checks for the defects fixed in this version (see [Fixed defects](#fixed-defects)). |

## Fixed defects

These defects were found while writing the tests and are fixed in `src/`. Each one keeps a regression check, so they cannot come back unnoticed: BUG-01 to BUG-23 in [`KnownBugsTest`](test/github/alexozk/database/KnownBugsTest.java) (BUG-21 lives in `MigrationSchemaTest`), BUG-24 and later in the cross-database suites (`QueryDifferentialTest`, `TypeRoundTripTest`, `ModelBehaviourTest`, `SchemaAndExportTest`, `ConnectionRobustnessTest`, `DialectTest`, `MigrationTypeChangeTest`, `SqlInjectionFuzzTest`, `QueryModelJsonTest`, `DatabaseApiTest`, `ModelEdgeTest`, `ValidationEdgeTest`, `QueryExtrasTest`, `MigrationApiTest`, `MigrationScenarioTest`, `MigrationFlagsTest`, `GeneralAreasTest`, `HelpersAndConversionsTest`, `SynchronizedMigrationTest`), on SQLite and PostgreSQL.

| ID | What was wrong | Now |
|---|---|---|
| BUG-01 | `Model.insert/update/delete` or a nested `executeTransaction` inside a transaction committed it early. | Nested calls join the outer transaction and roll back with it. |
| BUG-02 | `Model.insert` through `SynchronizedDatabase` / pools failed on SQLite (`getJdbc()` returned `null`). | `SynchronizedDatabase` delegates `getJdbc()`, `getHost()`, `getPort()`, ... |
| BUG-03 | JSON query: an array value was bound as one parameter. | `{"city": ["A","B"]}` renders `IN (?, ?)`. |
| BUG-04 | JSON query: an invalid operator silently dropped the filter. | The operator never reaches the SQL, and leaving it out is now reported with a warning (see [Queries from JSON](#queries-from-json)). |
| BUG-05 | A partial `select` could not be mapped into models. | Only the selected columns are filled. |
| BUG-06 | `countDistinct` counted non-null rows. | Renders `count(DISTINCT col)`. |
| BUG-07 | `Model.save()` returned `false` after inserting. | Returns `true` on insert or update. |
| BUG-08 | `refresh(columns)` reloaded every column. | Reloads only the requested columns. |
| BUG-09 | `QueryModel.get(ModelList)` kept stale models. | Reuses and refreshes the models in the list. |
| BUG-10/11 | `byte[]` fields were not read back from BLOB columns. | BLOB and `NULL` are read correctly. |
| BUG-12 | Enum fields were missing from `toJson()` (and were bound as objects). | Written and bound by `name()`. |
| BUG-13/14 | `CastUtil` threw `ClassCastException` for `Boolean` and `Integer` values. | Booleans and any `Number` are converted. |
| BUG-15 | Global listeners never received `onRefresh`. | `onRefresh` then `afterRefresh`. |
| BUG-16 | `DEFAULT_LISTENER` / `setDebugger(true)` never saw queries. | Every executed statement is reported. |
| BUG-17 | `PoolDynamicDatabase` broke after a failed connection. | Failed connections are not added to the pool. |
| BUG-18 | `SeederUtil.json(db, class, InputStream)` always failed. | Parses only the bytes read. |
| BUG-19 | `connect(true)` failed on SQLite. | Opens the file read-only (`open_mode=1`). |
| BUG-20 | Migration DDL used `"` on MySQL. | Uses the dialect's quote (backticks on MySQL). |
| BUG-21 | SQLite JDBC 3.34.0 could not drop columns. | Fixed by upgrading to SQLite JDBC 3.54.1.0. |
| BUG-22 | `@ValidationDouble` without `min` rejected `0` and negatives. | Default `min` is `-Double.MAX_VALUE`. |
| BUG-23 | `NOT_EXISTS` and `@ValidationLong(minVolume)` used the wrong code. | `CODE_NOT_EXISTS` (13) and `CODE_MIN_VALUE` (10). |
| BUG-24 | `orWhereIn(col, list)` bound the whole list as one parameter. | Renders `OR col IN (?, ?, ...)`. |
| BUG-25 | `orWhereNotIn` / `orWhereNotInValues` rendered `IN` and bound `"<>"` as a value. | Renders `OR col NOT IN (...)`. |
| BUG-26 | Two parenthesis groups in a row merged: `(a OR b) AND (c OR d)` became `(a OR b AND c OR d)`. | Each group keeps its own parentheses. |
| BUG-27 | `orIs()` was joined with `AND`. | Joined with `OR`. |
| BUG-28 | A `null` `java.util.Date` field threw `NullPointerException` on insert/update. | Stored as `NULL`. |
| BUG-29 | `java.util.Date` lost the time of day on PostgreSQL. | Bound as a `TIMESTAMP`. |
| BUG-30 | `Double`/`Float` columns were `NUMERIC`: PostgreSQL kept only 15/6 significant digits and MySQL no decimals at all (`DECIMAL(10,0)`). | New columns are `DOUBLE PRECISION` (see the upgrade note below). |
| BUG-31 | `@Column(numeric = 10, decimal = 2)` created `DECIMAL(2,10)`. | Creates `DECIMAL(10,2)`. |
| BUG-32 | `Time` lost its seconds in JSON (`HH:mm`). | Written as `HH:mm:ss`; `HH:mm` is still read. |
| BUG-33 | Enum and `java.util.Date` parameters of `where(...)` failed on PostgreSQL. | Bound as `name()` and `TIMESTAMP` on every database. |
| BUG-34 | `defaultValue` was never applied by `insert()` (it sent `NULL`). | `null` fields with a default are left out of the INSERT. |
| BUG-35 | `foreignInsert` of a related model without a database silently stored `NULL`. | Uses the owner's database; a failure aborts the insert. |
| BUG-36 | `getNextSequecialId` / `getNextSequecialIdAndIncrement` threw `UnsupportedOperationException` on SQLite. | Implemented with `sqlite_sequence`. |
| BUG-37 | `getAsInsertSql()` and JSON results turned binary values into `"[B@1a2b3c"`. | Dialect binary literals in SQL, Base64 in JSON. |
| BUG-38 | `getAsInsertSql()` did not escape backslashes for MySQL. | MySQL literals double them. |
| BUG-39 | A failed statement outside a transaction left the transaction open (PostgreSQL "idle in transaction", SQLite file locked for other connections) and the statement unclosed. | Rolled back, committed out and closed. |
| BUG-40 | `executeFile` ran only the first statement on SQLite and read the file with the platform charset. | Runs the whole script, read as UTF-8. |
| BUG-41 | `tryDropDatabase` failed on PostgreSQL ("cannot run inside a transaction block"); `tryCreateDatabase` returned `false` after creating. | Both run with auto-commit and return `true`. |
| BUG-42 | `PoolDynamicDatabase` stored `null` when a new connection was refused while growing, breaking every later allocation. | Shares the least used connection instead. |
| BUG-43 | The hand-built table example of this README failed on PostgreSQL (`BOOLEAN DEFAULT 1`). | Uses `defaultValue("true")`. |
| BUG-44 | Dropping columns: names were not quoted (keyword and camelCase columns failed), SQLite dropped only the first of several columns and refused indexed or unique columns. | Quoted names, one statement per column in a transaction, SQLite table rebuild when the column is indexed, unique, a foreign key or the primary key. |
| BUG-45 | **Security.** JSON `"select"`, `"orderBy"` (array form) and `"groupBy"` accepted SQL expressions: `{"select": ["upper((SELECT secret FROM other_table))"]}` read any table. | Only selectable model columns are accepted; anything else is ignored. |
| BUG-46 | **Security.** JSON `"join": {"on": ...}` was inserted as raw SQL. | Only `a.b = c.d` comparisons joined by `AND`, with quoted names; anything else throws `IllegalArgumentException`. |
| BUG-47 | **Security.** `select`, `orderBy` and `groupBy` passed any `name(...)` as raw SQL, including subqueries, stacked statements and functions such as `pg_sleep` or `query_to_xml`. | Expressions are checked against a function allowlist and rendered again with every name quoted; new `orderByRaw` and `groupByRaw` for the rest. |
| BUG-48 | **Security.** `createTable`, `createDatabase`, `dropDatabase`, `dropIndex`, `addColumn` and `getAsInsertSql` did not escape quotes in names: `tryCreateDatabase("x\"; DROP TABLE t; --")` dropped `t` on PostgreSQL. | Every generated name goes through `Dialect.quoteName`. |
| BUG-49 | A failed metadata read (`getColumns`, `getColumnsAsJson`, `getTables`, `foreingKeys`, ...) left PostgreSQL in "current transaction is aborted" until a manual rollback. | Metadata reads are rolled back like statements; names with NUL throw `IllegalArgumentException`. |
| BUG-50 | `tryExecuteAsJson(String)` returned `null` on error instead of throwing. | Throws `SQLException`; `executeAsJson(String)` still returns `null`. |
| BUG-51 | **Security.** A JSON join could target any table (for example the users table joined on a hidden column), so a client could test values of unrelated tables. | Only foreign-key tables of the model or tables allowed with `allowJsonJoins`; `local` and the model side of `on` must be selectable model columns. |
| BUG-52 | Integer, Short, Long and Byte fields filled from JSON wrapped or truncated silently: `300` became `44` in a `Byte`, `3000000000` overflowed an `Integer`, `1.5` became `1`. | Exact conversion; a value outside the range or with a fraction becomes `null` (like other invalid values). |
| BUG-53 | A JSON filter on a `List` field compared the column with `NULL` (the converted list was discarded). | Lists are converted like arrays of their `listType`. |
| BUG-54 | `Model.hashCode()` changed when a column changed, so an edited model could not be found or removed from a `HashSet`/`HashMap`; `ModelSerial.equals` treated two unsaved models (`id == null`) as equal, so a set of new models kept only one. | Identity hash for `Model`; `ModelSerial` is equal only by instance or by the same class and saved id, with a hash per class. |
| BUG-55 | `ModelList.getColumn`/`getColumnAsList` returned an array of nulls for a column the model does not have. | Return `null`, as documented. |
| BUG-56 | Size limits written with units (`@ValidationLong(maxVolume = "2MB")`, `"10kb"`, `"1.5g"`) threw `NumberFormatException` during validation. | `getVolume` accepts `b`, `k`/`kb`, `m`/`mb`, `g`/`gb`, decimals and spaces; other text throws `IllegalArgumentException` with a clear message. |
| BUG-57 | Join types `"LEFT"`, `"RIGHT"`, `"INNER"` (without `JOIN`), documented as accepted, threw `IllegalArgumentException`. | Accepted, as are `LEFT/RIGHT OUTER JOIN` and `JOIN` alone. |
| BUG-58 | `tryExecuteReturnigGeneratedKeys(callback, sql)` and `...AsJson(sql)` without parameters never returned the keys (`execute()` is `false` for an INSERT). | The keys are read after every execution. |
| BUG-59 | Migration `Column.nullable(boolean)` was inverted, so SQLite and MySQL read nullable columns back as `NOT NULL` (PostgreSQL inverted it a second time). | `nullable(true)` accepts `NULL`; every dialect reads `NOT NULL` correctly. |
| BUG-60 | `foreingKeys(table)` did not say which table and column a key references. | New `foreign_table` and `foreign_column` keys. |
| BUG-61 | Dates and times from JSON were parsed leniently: `"2024-02-30"` became 1 March, `"02/13/2024"` became 2 January 2025 and trailing text was ignored; invalid text threw `NullPointerException` for `Date`/`Timestamp` fields and `ParseException` for `Time`. | Strict parsing of the whole text; anything that is not a real date or time becomes `null`. |
| BUG-62 | A nested model column holding text that is not JSON printed a stack trace to standard output. | Reported through `LogDatabase` like other unreadable values. |
| BUG-63 | `Byte[]` and `List<Byte>` fields were saved as nothing: they were missing from `toJson()` and read back as `null`; a numeric value read into a `byte[]` field threw. | Stored like `byte[]` (BLOB/BYTEA, Base64 in JSON); a `null` element is refused instead of being lost. |
| BUG-64 | Booleans read from text or JSON: `"1"`, `"t"` (how PostgreSQL writes booleans as text) and the JSON number `1` became `false`. | `true/t/1/yes/y/on` and `false/f/0/no/n/off`; anything else is `null`. |
| BUG-65 | A failed rollback printed its stack trace to the console. | Reported through `LogDatabase`. |
| BUG-66 | `ModelUtil.toJson(Column)` wrote the `text` key twice. | Each flag once. |
| BUG-67 | `java.sql.Blob` fields were accepted but could not be saved or read back the same way on every database. | Refused with a message pointing to `byte[]` (migration, insert, query, `toJson`). |
| BUG-68 | `getColumns` did not read foreign keys, so a migration could not tell when one changed. | Columns carry the referenced table and column and the `ON DELETE`/`ON UPDATE` actions; `getChangedForeignKeys()` reports the differences with the model. |
| BUG-69 | SQLite did not enforce foreign keys: `ON DELETE CASCADE` declared by models never ran and orphan rows were accepted, unlike PostgreSQL and MySQL. | Every SQLite connection enforces them unless its properties say `foreign_keys=false`; `dropAllTables()` works in any order. |
| BUG-70 | `Migration.migrate` created tables in the order of the list, so a model listed before the model it references failed on PostgreSQL and MySQL. | Referenced tables are created first (`Migration.sortByDependencies`). |
| BUG-71 | `Migration.drop` dropped tables in the order of the list: a parent listed before its child failed (PostgreSQL, MySQL, SQLite with foreign keys), and the tables dropped before the error stayed dropped. | Children are dropped first, all in one schema change; on SQLite foreign keys are suspended meanwhile, so even cycles can be dropped. |
| BUG-72 | `SeederUtil.json(db, models, {...})` seeded tables in the order of the JSON keys and committed row by row: a child before its parent failed, and a failure left part of the seed behind. | Parents first, whatever the key order, in one transaction; a row that cannot be read or inserted makes it return `false` with nothing kept. |
| BUG-73 | `NOT NULL`, `UNIQUE` and `DEFAULT` added, changed or removed on an existing column in the model were never applied by the migration. | Applied on every engine (`getChangedFlagColumns()`, `getChangeFlagsQueries()`), in one transaction, without false changes from the way each engine writes defaults back; `getColumns` now reads single-column `UNIQUE`. |
| BUG-74 | An index removed from the model (`index = true` taken away) was never dropped. | The index the migration created for the field is dropped; hand-made and custom-named indexes are kept (`getRemovedIndexes()`). |
| BUG-75 | `Migration.migrate` on a class without `@Table` threw `NullPointerException`. | `IllegalArgumentException` naming the class, before any table is touched. |
| BUG-76 | `varchar = 0` made `cutOffStringLength` empty the string and the validation reject every non-empty value, while the column got the default size. | `0` or less means the default size everywhere. |
| BUG-77 | `SeederUtil.json` ignored the `id` given in the JSON for serial keys, so children pointed at parents only when the generated ids happened to match. | The given id is inserted; PostgreSQL sequences are moved past it (`Database.syncSequence`). |
| BUG-78 | A seed value of the wrong type became `NULL` without notice. | Still stored as `NULL`, with a warning on the terminal naming the table, row, column, value and expected type (`LogDatabase.warn`). |
| BUG-79 | `SeederUtil.json(db, Model.class, array)` returned `true` when rows failed, and kept the rows inserted before the failure. | One transaction; any failed row makes it return `false` with nothing kept. |
| BUG-80 | Dates read as text were only understood as `yyyy-MM-dd HH:mm:ss.SSS`: SQLite's `CURRENT_TIMESTAMP`, `CURRENT_DATE` and `CURRENT_TIME`, and dates written by other programs, became `NULL` without notice. | Every date format of the JSON parser, times as `HH:mm[:ss[.SSS]]`, and fractions of any length (`.5` is half a second); impossible dates are still refused. |
| BUG-81 | `toTime` threw `ClassCastException` for epoch milliseconds given as `Short`, `Double` or `BigDecimal`. | Any number is read as milliseconds. |
| BUG-82 | A `@ValidationCustom` rule that threw, or could not be created, was skipped, so the value passed validation. | The value is invalid (`CODE_INVALID_VALUE`, naming the rule but not the exception) and the cause is printed with `LogDatabase.warn`. |
| BUG-83 | `ModelList.set(JsonArray)` threw on an element that was not an object; `getColumnAsList` with a type that did not match returned the values. | Such elements are skipped; `getColumnAsList` returns `null`, like `getColumn`. |
| BUG-84 | `Table.serial(column)` was only numbered on PostgreSQL. | Auto-incremented primary key on every engine, like `bigserial`. |
| BUG-85 | After `Table.setDatabase`, the table name followed the new dialect but the columns kept the old one, so the DDL mixed both. | Columns added with the type methods take the types and quoting of the new dialect; types given as text keep their text. |
| BUG-86 | `SynchronizedDatabase.migrate` returned a pending migration bound to the wrapped database, so running it skipped the wrapper's lock and could interleave with other threads on the same connection. | The migration is built on the wrapper, so every statement goes through it. |
| BUG-87 | `SynchronizedDatabase` did not pass on `tryDropDatabase()` (on SQLite it sent `DROP DATABASE` instead of deleting the file), `getConnectUrl`, `getDeclaredColumnTypes` and `tryExecuteScript`. | Passed on to the wrapped database; a test fails if a driver method is ever left out again. |
| BUG-88 | A `PoolDynamicDatabase` connection used after `releaseDatabase` (or released twice while another borrower used it) was reopened by the automatic reconnection, outside the pool, and never closed: idle sessions with the pool's name piled up on the server. | A connection closed with `disconnect()` is reopened only by `connect()`; statements on it fail with SQL state `08003`. |
| BUG-89 | `tryConnect` left the new connection open on the server when `setReadOnly` or `setAutoCommit` failed right after opening it. | The connection is closed before the error is thrown. |
| BUG-90 | `SynchronizedDatabase.tryReconnect()` always returned `false` and never reopened the wrapped connection. | Passed on to the wrapped database. |
| BUG-91 | **Security.** A checked expression with two unary minus signs (`abs(- -2)`) was rendered as `abs(--2)`: in PostgreSQL and SQLite `--` starts a comment, so an expression taken from a client could get around the check. | Rendered `- -2`; a rendering with a comment or `;` outside quotes is refused. |
| BUG-92 | **Security.** Host and database names were written into the JDBC URL as is: `?`, `&` or `/` in them added driver properties (`ApplicationName`, MySQL's `allowLoadLocalInfile`) or chose another database. | Hosts are checked (08001), database names percent-encoded, SQLite paths with `?` refused. |
| BUG-93 | **Security.** A JSON join could compare a model column with a column the joined model hides (`select = false`), so the rows returned told whether hidden values matched. | Joins to models allowed with `allowJsonJoins(Class...)` or referenced by `foreignKey` accept only their selectable columns. |
| BUG-94 | `getAsInsertSql` wrote PostgreSQL texts with backslashes as `'...'`, which breaks (and changes meaning) with `standard_conforming_strings = off`. | Such texts are written as `E'...'` with the backslashes doubled. |
| BUG-95 | `getAsInsertSql` wrote `NaN` and infinities as bare words, which are not valid SQL. | `'NaN'`/`'Infinity'` on PostgreSQL, `9e999`/`null` on SQLite, `null` on MySQL. |
| BUG-96 | `getAsInsertSql` wrote TIME columns as a full date that could not be loaded, cut timestamps to milliseconds and wrote `timestamptz` without its offset. | Dates and times are written with the driver's own text. |
| BUG-97 | An automatic reconnection opened a read-only connection as read/write. | It keeps the mode of the last `connect` or `setReadOnly`. |

**Upgrading existing tables.** Tables created by earlier versions have `NUMERIC` columns for `Double`/`Float` fields. The next `Migration.migrate(...)` converts them to `DOUBLE PRECISION` (see [type changes](#migrations-and-seeders)); call `db.migrate(Model.class).getChangeTypeQuery()` first to see what will run. Values that MySQL already stored without decimals (`DECIMAL(10,0)`) cannot be recovered.

## Project structure

```text
src/github/alexozk/database/
├── Database.java, PostgreSQL.java, MySQL.java, SQLite.java   connections and raw SQL
├── SynchronizedDatabase.java, PoolDatabase.java, PoolDynamicDatabase.java
├── dialect/       SQL differences per database (types, quoting, operators)
├── query/         Query, QueryModel, CreatedClause, RenderedClause
├── model/         Model, ModelSerial, ModelList, @Table, @Column, listeners
│   └── cast/      Java ⇄ SQL ⇄ JSON conversion per field type
├── migration/     Migration, Table, Column, Seeder, SeederUtil
└── validation/    Validator, Invalid, validation annotations
test/github/alexozk/database/   test suites + RunAllTest
docs/                           documentation site (index.html + style.css)
lib/                            Gson and JDBC drivers
```

## Contributing

Contributions are welcome as long as the coding style of the project is respected. Please run `RunAllTest` before opening a pull request and add a test for every fix or feature.
