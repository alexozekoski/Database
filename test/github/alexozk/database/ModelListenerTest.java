package github.alexozk.database;

import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelListener;
import github.alexozk.database.model.ModelListenerAdapter;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Lifecycle hooks: instance callbacks and global listeners registered with Model.addListener. */
public final class ModelListenerTest {

    static final List<String> EVENTS = new ArrayList<>();

    @Table("listener_users")
    public static class User extends ModelSerial<User> {

        @Column("name")
        public String name;

        @Override
        public void onInsert() {
            EVENTS.add("hook:onInsert");
        }

        @Override
        public void afterInsert() {
            EVENTS.add("hook:afterInsert");
        }

        @Override
        public void onUpdate(String[] columns) {
            EVENTS.add("hook:onUpdate");
        }

        @Override
        public void afterUpdate(String[] columns) {
            EVENTS.add("hook:afterUpdate");
        }

        @Override
        public void onDelete() {
            EVENTS.add("hook:onDelete");
        }

        @Override
        public void afterDelete() {
            EVENTS.add("hook:afterDelete");
        }

        @Override
        public void onSelect() {
            EVENTS.add("hook:onSelect");
        }

        @Override
        public void afterSelect() {
            EVENTS.add("hook:afterSelect");
        }

        @Override
        public void onRefresh(String[] columns) {
            EVENTS.add("hook:onRefresh");
        }

        @Override
        public void afterRefresh(String[] columns) {
            EVENTS.add("hook:afterRefresh");
        }
    }

    @Table("listener_other")
    public static class Other extends ModelSerial<Other> {

        @Column("name")
        public String name;
    }

    static final class Recorder extends ModelListenerAdapter<User> {

        @Override
        public void onInsert(User model) {
            EVENTS.add("listener:onInsert");
            model.name = model.name == null ? null : model.name.trim().toUpperCase();
        }

        @Override
        public void afterInsert(User model) {
            EVENTS.add("listener:afterInsert:" + model.id);
        }

        @Override
        public void onUpdate(User model, String[] columns) {
            EVENTS.add("listener:onUpdate:" + Arrays.toString(columns));
        }

        @Override
        public void afterUpdate(User model, String[] columns) {
            EVENTS.add("listener:afterUpdate");
        }

        @Override
        public void onDelete(User model) {
            EVENTS.add("listener:onDelete");
        }

        @Override
        public void afterDelete(User model) {
            EVENTS.add("listener:afterDelete");
        }

        @Override
        public void onSelect(User model) {
            EVENTS.add("listener:onSelect");
        }

        @Override
        public void afterSelect(User model) {
            EVENTS.add("listener:afterSelect:" + model.name);
        }

        @Override
        public void afterRefresh(User model, String[] columns) {
            EVENTS.add("listener:afterRefresh");
        }
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ModelListenerTest");
        SQLite db = TestKit.memory();
        Recorder recorder = new Recorder();
        try {
            Migration.migrate(db, User.class, Other.class);
            Model.addListener(User.class, recorder);
            t.check(Model.getListeners(User.class).contains(recorder), "addListener registers the listener");

            User user = new User();
            user.setDatabase(db);
            user.name = "  ana  ";
            user.tryInsert();
            t.equal(EVENTS, Arrays.asList("hook:onInsert", "listener:onInsert", "hook:afterInsert", "listener:afterInsert:1"),
                    "Insert order: hook -> listener, before -> after");
            t.equal(db.query(User.class).tryGet(1L).name, "ANA", "Listener changes made in onInsert are persisted");

            EVENTS.clear();
            db.query(User.class).tryGet(1L);
            t.equal(EVENTS, Arrays.asList("hook:onSelect", "listener:onSelect", "hook:afterSelect", "listener:afterSelect:ANA"),
                    "Select order and afterSelect sees mapped values");

            EVENTS.clear();
            user.name = "Ana Maria";
            user.tryUpdate("name");
            t.equal(EVENTS.get(0), "hook:onUpdate", "Update calls the instance hook first");
            t.equal(EVENTS.get(1), "listener:onUpdate:[name, updated]",
                    "Listener receives the updated column list (ModelSerial adds 'updated')");
            t.equal(EVENTS.subList(2, 4), Arrays.asList("hook:afterUpdate", "listener:afterUpdate"), "afterUpdate hooks run");

            EVENTS.clear();
            user.tryRefresh();
            t.check(EVENTS.contains("hook:onRefresh") && EVENTS.contains("hook:afterRefresh"), "Refresh calls instance hooks");
            t.check(EVENTS.contains("listener:afterRefresh"), "Refresh notifies listeners");

            EVENTS.clear();
            Other other = new Other();
            other.setDatabase(db);
            other.name = "isolated";
            other.tryInsert();
            t.check(EVENTS.isEmpty(), "Listeners are scoped to their model class");
            t.equal(db.query(Other.class).tryGet(other.id).name, "isolated", "Other model is not transformed");

            EVENTS.clear();
            user.tryDelete();
            t.equal(EVENTS, Arrays.asList("hook:onDelete", "listener:onDelete", "hook:afterDelete", "listener:afterDelete"),
                    "Delete order");
            EVENTS.clear();
            user.tryDelete();
            t.equal(EVENTS, Arrays.asList("hook:onDelete", "listener:onDelete"), "afterDelete is skipped when no row was deleted");

            ModelListener<User> failing = new ModelListenerAdapter<User>() {
                @Override
                public void onInsert(User model) {
                    throw new IllegalStateException("blocked by listener");
                }
            };
            Model.addListener(User.class, failing);
            User blocked = new User();
            blocked.setDatabase(db);
            blocked.name = "blocked";
            t.check(!blocked.insert(), "A listener exception aborts insert()");
            t.equal(db.query(User.class).where("name", "BLOCKED").tryCount(), 0L, "Aborted insert writes nothing");
            t.check(Model.removeListener(User.class, failing), "removeListener returns true for a registered listener");

            t.check(Model.removeListener(User.class, recorder), "removeListener(recorder)");
            t.check(!Model.removeListener(User.class, recorder), "removeListener returns false when already removed");
            t.check(!Model.removeListener(Other.class, new ModelListenerAdapter<Other>()),
                    "removeListener returns false for a class without listeners");
            EVENTS.clear();
            User silent = new User();
            silent.setDatabase(db);
            silent.name = "silent";
            silent.tryInsert();
            t.equal(EVENTS, Arrays.asList("hook:onInsert", "hook:afterInsert"), "Removed listener no longer fires");
            t.equal(db.query(User.class).tryGet(silent.id).name, "silent", "Removed listener no longer transforms data");
        } finally {
            Model.removeListener(User.class, recorder);
            db.tryDisconnect();
        }
        t.done();
    }
}
