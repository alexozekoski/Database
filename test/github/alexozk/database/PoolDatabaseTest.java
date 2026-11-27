package github.alexozk.database;

import com.google.gson.JsonObject;
import java.io.File;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** PoolDatabase (fixed, round-robin) and PoolDynamicDatabase (grows/shrinks between min and max). */
public final class PoolDatabaseTest {

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("PoolDatabaseTest");
        File file = TestKit.tempFile("pool", ".db");
        SQLite setup = TestKit.file(file);
        setup.tryExecuteVoid("CREATE TABLE pool_items (id INTEGER PRIMARY KEY, name TEXT)");
        setup.tryExecuteUpdate("INSERT INTO pool_items (name) VALUES (?)", "shared");
        setup.tryDisconnect();

        JsonObject config = new JsonObject();
        config.addProperty("jdbc", SQLite.JDBC);
        config.addProperty("database", file.getAbsolutePath());
        fixed(t, config);
        dynamic(t, config);
        t.done();
    }

    private static void fixed(TestKit t, JsonObject config) throws Exception {
        PoolDatabase pool = new PoolDatabase("fixed-pool", 3, config);
        try {
            List<SynchronizedDatabase> databases = pool.getDatabases();
            t.equal(databases.size(), 3, "PoolDatabase opens the requested number of connections");
            boolean allConnected = true;
            for (SynchronizedDatabase db : databases) {
                allConnected &= db.isConnected();
            }
            t.check(allConnected, "Every pooled connection is connected up front");
            t.equal(databases.get(1).getApplicationName(), "fixed-pool - 1", "Pooled connections get an application name");
            SynchronizedDatabase first = pool.getNextDatabase();
            SynchronizedDatabase second = pool.getNextDatabase();
            SynchronizedDatabase third = pool.getNextDatabase();
            SynchronizedDatabase fourth = pool.getNextDatabase();
            t.check(first == databases.get(0) && second == databases.get(1) && third == databases.get(2),
                    "getNextDatabase walks the pool in order");
            t.check(fourth == first, "getNextDatabase wraps around (round-robin)");
            t.equal(second.executeAsJson("SELECT name FROM pool_items").get(0).getAsJsonObject().get("name").getAsString(),
                    "shared", "Pooled connection queries the configured database");
            t.check(second.getDefaultDatabase() instanceof SQLite, "SynchronizedDatabase wraps the concrete driver");
            t.equal(pool.getName(), "fixed-pool", "PoolDatabase.getName");
            pool.setName("renamed");
            t.equal(pool.getName(), "renamed", "PoolDatabase.setName");
            t.equal(new PoolDatabase("empty", 0, config).getNextDatabase(), null, "Empty pool returns null");
        } finally {
            for (SynchronizedDatabase db : pool.getDatabases()) {
                db.disconnect();
            }
        }
    }

    private static void dynamic(TestKit t, JsonObject config) throws Exception {
        PoolDynamicDatabase pool = new PoolDynamicDatabase("dyn", 1, 3, config);
        t.check(pool.getMin() == 1 && pool.getMax() == 3 && "dyn".equals(pool.getName()), "PoolDynamicDatabase keeps min/max/name");
        SynchronizedDatabase a = pool.allocateNextDatabase();
        t.check(a != null && a.isConnected(), "First allocation opens a connection");
        t.equal(a.getApplicationName(), "dyn-1", "Dynamic connections are numbered");
        SynchronizedDatabase b = pool.allocateNextDatabase();
        SynchronizedDatabase c = pool.allocateNextDatabase();
        t.check(a != b && b != c && a != c, "Busy connections make the pool grow");
        SynchronizedDatabase d = pool.allocateNextDatabase();
        t.check(d == a || d == b || d == c, "At max size the least-used connection is shared");
        Set<SynchronizedDatabase> distinct = new HashSet<>();
        distinct.add(a);
        distinct.add(b);
        distinct.add(c);
        distinct.add(d);
        t.equal(distinct.size(), 3, "Pool never exceeds max connections");
        t.equal(b.executeAsJson("SELECT COUNT(*) AS total FROM pool_items").get(0).getAsJsonObject().get("total").getAsInt(), 1,
                "Allocated connection can query");

        t.equal(pool.releaseDatabase(d), 1, "Releasing a shared connection returns its remaining usage");
        t.equal(pool.releaseDatabase(c == d ? b : c), 0, "Releasing an idle connection returns 0");
        SynchronizedDatabase released = c == d ? b : c;
        t.check(!released.isConnected(), "Idle connections above min are closed and removed");
        t.equal(pool.releaseDatabase(released), -1, "Releasing a removed connection returns -1");
        t.equal(pool.releaseDatabase(null), -1, "Releasing null returns -1");
        SynchronizedDatabase remaining = d == a ? b : a;
        pool.releaseDatabase(remaining);
        pool.releaseDatabase(d);
        int open = (a.isConnected() ? 1 : 0) + (b.isConnected() ? 1 : 0) + (c.isConnected() ? 1 : 0);
        t.equal(open, 1, "Pool shrinks back to min connections");
        SynchronizedDatabase again = pool.allocateNextDatabase();
        t.check(again != null && again.isConnected(), "Pool keeps serving after shrinking");
        pool.releaseDatabase(again);
        pool.setMin(0);
        pool.setMax(5);
        t.check(pool.getMin() == 0 && pool.getMax() == 5, "setMin/setMax");
        pool.releaseDatabase(again);
        TestKit.quietly(again::tryDisconnect);

        JsonObject broken = new JsonObject();
        broken.addProperty("jdbc", SQLite.JDBC);
        broken.addProperty("database", new File(System.getProperty("java.io.tmpdir"), "missing-" + System.nanoTime() + "/x.db").getPath());
        t.equal(new PoolDynamicDatabase("broken", 0, 2, broken).allocateNextDatabase(), null,
                "allocateNextDatabase returns null when the connection cannot be opened");
    }
}
