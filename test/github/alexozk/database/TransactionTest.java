package github.alexozk.database;

import java.io.File;
import java.util.concurrent.atomic.AtomicReference;

/** executeTransaction commit/rollback semantics, verified from a second connection (SQLite file). */
public final class TransactionTest {

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("TransactionTest");
        File file = TestKit.tempFile("transaction", ".db");
        SQLite db = TestKit.file(file);
        SQLite observer = TestKit.file(file);
        try {
            db.tryExecuteVoid("CREATE TABLE accounts (id INTEGER PRIMARY KEY, owner TEXT NOT NULL, balance INTEGER NOT NULL)");
            db.tryExecuteUpdate("INSERT INTO accounts (id, owner, balance) VALUES (?, ?, ?)", 1, "Ana", 100);
            db.tryExecuteUpdate("INSERT INTO accounts (id, owner, balance) VALUES (?, ?, ?)", 2, "Bruno", 50);
            t.equal(balance(observer, 1), 100, "Statements outside a transaction are committed immediately");

            db.executeTransaction(tx -> {
                tx.tryExecuteUpdate("UPDATE accounts SET balance = balance - ? WHERE id = ?", 30, 1);
                tx.tryExecuteUpdate("UPDATE accounts SET balance = balance + ? WHERE id = ?", 30, 2);
            });
            t.equal(balance(observer, 1), 70, "Successful transaction commits the debit");
            t.equal(balance(observer, 2), 80, "Successful transaction commits the credit");

            IllegalStateException failure = new IllegalStateException("insufficient funds");
            try {
                db.executeTransaction(tx -> {
                    tx.tryExecuteUpdate("UPDATE accounts SET balance = balance - ? WHERE id = ?", 500, 1);
                    t.equal(balance(tx, 1), -430, "Changes are visible inside the transaction");
                    throw failure;
                });
                t.check(false, "executeTransaction rethrows the failure");
            } catch (IllegalStateException thrown) {
                t.check(thrown == failure, "executeTransaction rethrows the original exception");
            }
            t.equal(balance(db, 1), 70, "Failed transaction is rolled back (same connection)");
            t.equal(balance(observer, 1), 70, "Failed transaction is rolled back (other connection)");

            try {
                db.executeTransaction(tx -> {
                    tx.tryExecuteUpdate("UPDATE accounts SET balance = ? WHERE id = ?", 0, 2);
                    tx.tryExecuteUpdate("INSERT INTO accounts (id, owner, balance) VALUES (?, ?, ?)", 3, null, 1);
                });
                t.check(false, "SQL errors abort the transaction");
            } catch (java.sql.SQLException expected) {
                t.check(true, "SQL errors propagate as SQLException");
            }
            t.equal(balance(observer, 2), 80, "SQL error rolls back earlier statements of the same transaction");
            t.equal(count(observer), 2, "SQL error leaves no partial insert");

            AtomicReference<Exception> received = new AtomicReference<>();
            db.executeTransaction(tx -> {
                tx.tryExecuteUpdate("DELETE FROM accounts");
                throw new RuntimeException("callback");
            }, received::set);
            t.check(received.get() != null && "callback".equals(received.get().getMessage()),
                    "executeTransaction(tx, callback) passes the error to the callback");
            t.equal(count(observer), 2, "Callback variant also rolls back");
            t.succeeds(() -> db.executeTransaction(tx -> {
                throw new RuntimeException("swallowed");
            }, null), "executeTransaction(tx, null) does not throw");

            db.tryExecuteUpdate("UPDATE accounts SET owner = ? WHERE id = ?", "Ana Paula", 1);
            t.equal(owner(observer, 1), "Ana Paula", "Auto-commit is restored after a failed transaction");
            db.executeTransaction(tx -> tx.tryExecuteUpdate("UPDATE accounts SET owner = ? WHERE id = ?", "Bruno S.", 2));
            t.equal(owner(observer, 2), "Bruno S.", "A transaction after failures still commits");

            SynchronizedDatabase shared = new SynchronizedDatabase(db);
            try {
                shared.executeTransaction(tx -> {
                    tx.tryExecuteUpdate("UPDATE accounts SET balance = ? WHERE id = ?", 1, 1);
                    throw new IllegalArgumentException("rollback");
                });
            } catch (IllegalArgumentException expected) {
                // expected
            }
            t.equal(balance(observer, 1), 70, "SynchronizedDatabase.executeTransaction also rolls back");
        } finally {
            TestKit.quietly(observer::tryDisconnect);
            TestKit.quietly(db::tryDisconnect);
        }
        t.done();
    }

    private static int balance(Database db, int id) {
        return db.executeAsJson("SELECT balance FROM accounts WHERE id = ?", id).get(0).getAsJsonObject().get("balance").getAsInt();
    }

    private static String owner(Database db, int id) {
        return db.executeAsJson("SELECT owner FROM accounts WHERE id = ?", id).get(0).getAsJsonObject().get("owner").getAsString();
    }

    private static int count(Database db) {
        return db.executeAsJson("SELECT COUNT(*) AS total FROM accounts").get(0).getAsJsonObject().get("total").getAsInt();
    }
}
