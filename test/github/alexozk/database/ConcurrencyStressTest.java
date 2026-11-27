package github.alexozk.database;

import com.google.gson.JsonObject;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stress test: many threads share one SynchronizedDatabase (raw SQL + builder inserts + model reads),
 * then several threads borrow connections from a PoolDynamicDatabase.
 */
public final class ConcurrencyStressTest {

    private static final int WRITERS = 6;
    private static final int ROWS_PER_WRITER = 120;
    private static final int READERS = 3;

    @Table("stress_events")
    public static class Event extends ModelSerial<Event> {

        @Column("worker")
        public Integer worker;

        @Column("seq")
        public Integer seq;

        @Column("kind")
        public String kind;
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ConcurrencyStressTest");
        File file = TestKit.tempFile("stress", ".db");
        SynchronizedDatabase shared = new SynchronizedDatabase(new SQLite(file));
        shared.tryConnect();
        try {
            Migration.migrate(shared, Event.class);
            sharedConnection(t, shared);
        } finally {
            shared.tryDisconnect();
        }
        pooled(t, file);
        t.done();
    }

    private static void sharedConnection(TestKit t, SynchronizedDatabase db) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(WRITERS + READERS);
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger reads = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        long begin = System.nanoTime();
        for (int w = 0; w < WRITERS; w++) {
            final int worker = w;
            futures.add(executor.submit(() -> {
                try {
                    start.await();
                    for (int seq = 0; seq < ROWS_PER_WRITER; seq++) {
                        if (seq % 2 == 0) {
                            db.tryExecuteUpdate("INSERT INTO stress_events (worker, seq, kind, created, updated) VALUES (?, ?, ?, ?, ?)",
                                    worker, seq, "raw", 0, 0);
                        } else {
                            // Model.insert through SynchronizedDatabase is covered by KnownBugsTest (BUG-02).
                            long[] key = {0};
                            db.query().table("stress_events").set("worker", worker).set("seq", seq)
                                    .set("kind", "builder").set("created", 0).set("updated", 0)
                                    .tryExecuteInsert(rs -> {
                                        if (rs != null && rs.next()) {
                                            key[0] = rs.getLong(1);
                                        }
                                    });
                            if (key[0] <= 0) {
                                throw new IllegalStateException("Insert without generated key");
                            }
                        }
                    }
                } catch (Throwable error) {
                    errors.add(error);
                }
            }));
        }
        for (int r = 0; r < READERS; r++) {
            futures.add(executor.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < 150; i++) {
                        db.query(Event.class).where("kind", "builder").orderByDesc("id").limit(5).tryGet();
                        db.executeAsJson("SELECT MAX(id) AS id FROM stress_events");
                        reads.incrementAndGet();
                    }
                } catch (Throwable error) {
                    errors.add(error);
                }
            }));
        }
        start.countDown();
        for (Future<?> future : futures) {
            future.get(120, TimeUnit.SECONDS);
        }
        executor.shutdown();
        t.check(executor.awaitTermination(10, TimeUnit.SECONDS), "All worker threads finished");
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
        t.check(errors.isEmpty(), "No thread failed" + (errors.isEmpty() ? "" : ": " + errors.peek()));
        int expected = WRITERS * ROWS_PER_WRITER;
        t.equal(db.query(Event.class).tryCount(), (long) expected, "Every concurrent insert was committed (" + expected + " rows)");
        t.equal(db.executeAsJson("SELECT COUNT(DISTINCT id) AS total FROM stress_events").get(0).getAsJsonObject().get("total").getAsInt(),
                expected, "Generated ids are unique");
        t.equal(db.executeAsJson("SELECT COUNT(*) AS total FROM (SELECT worker, seq FROM stress_events GROUP BY worker, seq)")
                .get(0).getAsJsonObject().get("total").getAsInt(), expected, "No row was duplicated or lost");
        t.equal(reads.get(), READERS * 150, "Readers ran concurrently with writers");
        System.out.println("Shared connection: " + expected + " inserts + " + reads.get() + " read rounds in " + millis + " ms");
    }

    private static void pooled(TestKit t, File file) throws Exception {
        JsonObject config = new JsonObject();
        config.addProperty("jdbc", SQLite.JDBC);
        config.addProperty("database", file.getAbsolutePath());
        PoolDynamicDatabase pool = new PoolDynamicDatabase("stress", 1, 4, config);
        ExecutorService executor = Executors.newFixedThreadPool(8);
        ConcurrentLinkedQueue<Throwable> errors = new ConcurrentLinkedQueue<>();
        AtomicInteger borrowed = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int w = 0; w < 8; w++) {
            futures.add(executor.submit(() -> {
                for (int i = 0; i < 60; i++) {
                    SynchronizedDatabase db = pool.allocateNextDatabase();
                    try {
                        if (db == null) {
                            throw new IllegalStateException("Pool returned null");
                        }
                        db.tryExecute(rs -> {
                            if (!rs.next() || rs.getInt(1) != WRITERS * ROWS_PER_WRITER) {
                                throw new IllegalStateException("Unexpected row count");
                            }
                        }, "SELECT COUNT(*) FROM stress_events WHERE id > ?", 0);
                        borrowed.incrementAndGet();
                    } catch (Throwable error) {
                        errors.add(error);
                    } finally {
                        pool.releaseDatabase(db);
                    }
                }
            }));
        }
        for (Future<?> future : futures) {
            future.get(120, TimeUnit.SECONDS);
        }
        executor.shutdown();
        executor.awaitTermination(10, TimeUnit.SECONDS);
        t.check(errors.isEmpty(), "Pooled readers never failed" + (errors.isEmpty() ? "" : ": " + errors.peek()));
        t.equal(borrowed.get(), 8 * 60, "Every borrow/release cycle completed");
        SynchronizedDatabase last = pool.allocateNextDatabase();
        t.check(last != null && last.isConnected(), "Pool is still usable after the stress run");
        pool.releaseDatabase(last);
        TestKit.quietly(last::tryDisconnect);
    }
}
