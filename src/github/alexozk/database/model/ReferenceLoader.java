package github.alexozk.database.model;

import github.alexozk.database.Database;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Loads the models that the rows being read refer to (fields with {@code foreignKey}, or {@code foreign}/{@code key}),
 * after the rows themselves, without recursion.
 *
 * <p>While a query reads its rows, a reference is not loaded at once: the owner, the field and the id are noted.
 * When the outermost read ends, the noted ids are loaded level by level, one {@code WHERE id IN (...)} query per model
 * class and level (in groups of {@link #BATCH}), which notes the references of the loaded rows for the next level,
 * until nothing is left. Every model read in one load is kept by class and id, so:</p>
 * <ul>
 * <li>a row referenced by many rows is loaded once and shared (no query per row);</li>
 * <li>references that form a cycle (a row that is its own parent, two rows that point to each other) end on the
 * models already loaded, and a long chain of references is read with a loop, not with the Java stack;</li>
 * <li>a reference to a row that does not exist becomes a model that only has its id, so saving the owner again keeps
 * the value of the column.</li>
 * </ul>
 *
 * <p>{@code afterSelect} hooks and listeners of the models read run when the references are in place.</p>
 *
 * <p>The loader is per thread and lives while a read is in progress; reads started inside it join it.</p>
 *
 * @author alexo
 */
public final class ReferenceLoader {

    /** Most ids in one {@code IN (...)} list. */
    public static final int BATCH = 500;

    /** The loader of the read in progress in this thread, or {@code null}. */
    private static final ThreadLocal<ReferenceLoader> CURRENT = new ThreadLocal<>();

    /** One reference waiting for its model. */
    private static final class Pending {

        /** Model that holds the reference. */
        final Model owner;
        /** Field of the reference. */
        final Field field;
        /** Position in an array or list field, or {@code -1} for a single reference. */
        final int index;
        /** Class of the referenced model. */
        final Class<? extends Model> type;
        /** Id of the referenced row. */
        final Long id;
        /** Database to read it from. */
        final Database database;

        /**
         * Creates a pending reference.
         *
         * @param owner the model that holds it
         * @param field the field
         * @param index the position in an array or list, or {@code -1}
         * @param type the referenced class
         * @param id the referenced id
         * @param database the database
         */
        Pending(Model owner, Field field, int index, Class<? extends Model> type, Long id, Database database) {
            this.owner = owner;
            this.field = field;
            this.index = index;
            this.type = type;
            this.id = id;
            this.database = database;
        }
    }

    /** Key of a model in {@link #loaded}: its class and id. */
    private static final class Key {

        /** The model class. */
        final Class<?> type;
        /** The id. */
        final Long id;

        /**
         * Creates a key.
         *
         * @param type the model class
         * @param id the id
         */
        Key(Class<?> type, Long id) {
            this.type = type;
            this.id = id;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key && ((Key) other).type == type && Objects.equals(((Key) other).id, id);
        }

        @Override
        public int hashCode() {
            return 31 * type.hashCode() + Objects.hashCode(id);
        }
    }

    /** Reads in progress that joined this loader; the references are loaded when it drops to zero. */
    private int depth;

    /** Every model read by this load, by class and id. */
    private final Map<Key, Model> loaded = new HashMap<>();

    /** References waiting for the next level. */
    private List<Pending> pending = new ArrayList<>();

    /** Work to run once every reference is in place ({@code afterSelect} hooks). */
    private final List<Runnable> after = new ArrayList<>();

    /** Created by {@link #enter()} only. */
    private ReferenceLoader() {
    }

    /**
     * Starts a read: joins the loader of the read in progress in this thread, or creates one. Every call must be
     * followed by {@link #exit(boolean)}.
     *
     * @return the loader
     */
    public static ReferenceLoader enter() {
        ReferenceLoader loader = CURRENT.get();
        if (loader == null) {
            loader = new ReferenceLoader();
            CURRENT.set(loader);
        }
        loader.depth++;
        return loader;
    }

    /**
     * The loader of the read in progress in this thread.
     *
     * @return the loader, or {@code null} outside a read
     */
    public static ReferenceLoader current() {
        return CURRENT.get();
    }

    /**
     * Ends a read started with {@link #enter()}. When it is the outermost one and it succeeded, the references are
     * loaded and the waiting hooks run; the loader is then discarded.
     *
     * @param success whether the read succeeded; after a failure nothing more is loaded
     * @throws Exception if a referenced model cannot be read
     */
    public void exit(boolean success) throws Exception {
        if (--depth > 0) {
            return;
        }
        try {
            if (success) {
                resolve();
                for (int i = 0; i < after.size(); i++) {
                    after.get(i).run();
                }
            }
        } finally {
            CURRENT.remove();
        }
    }

    /**
     * Keeps a model that was read, so references to it reuse it.
     *
     * @param model the model; ignored when it is not {@link Serial} or has no id
     */
    public void register(Model model) {
        if (model instanceof Serial && ((Serial) model).getId() != null) {
            loaded.putIfAbsent(new Key(model.getClass(), ((Serial) model).getId()), model);
        }
    }

    /**
     * The model of a class and id already read by this load.
     *
     * @param type the model class
     * @param id the id
     * @return the model, or {@code null}
     */
    public Model known(Class<?> type, Long id) {
        return loaded.get(new Key(type, id));
    }

    /**
     * Notes a reference to load: when its model is read, it is put in the field (or at {@code index} of the array or
     * list held by the field).
     *
     * @param owner the model that holds the reference
     * @param field the field
     * @param index the position in an array or list, or {@code -1}
     * @param type the referenced class
     * @param id the referenced id
     */
    public void defer(Model owner, Field field, int index, Class<? extends Model> type, Long id) {
        pending.add(new Pending(owner, field, index, type, id, owner.getDatabase()));
    }

    /**
     * Runs work once every reference is in place.
     *
     * @param work the work
     */
    public void afterLoad(Runnable work) {
        after.add(work);
    }

    /**
     * Loads the noted references level by level until none is left.
     *
     * @throws Exception if a query fails
     */
    private void resolve() throws Exception {
        depth++; // reads made here join this loader instead of resolving on their own
        try {
            while (!pending.isEmpty()) {
                List<Pending> level = pending;
                pending = new ArrayList<>();
                Map<Class<? extends Model>, Map<Database, Set<Long>>> missing = new LinkedHashMap<>();
                for (Pending reference : level) {
                    if (!loaded.containsKey(new Key(reference.type, reference.id))) {
                        missing.computeIfAbsent(reference.type, k -> new LinkedHashMap<>())
                                .computeIfAbsent(reference.database, k -> new LinkedHashSet<>()).add(reference.id);
                    }
                }
                for (Map.Entry<Class<? extends Model>, Map<Database, Set<Long>>> byClass : missing.entrySet()) {
                    for (Map.Entry<Database, Set<Long>> byDatabase : byClass.getValue().entrySet()) {
                        load(byClass.getKey(), byDatabase.getKey(), new ArrayList<>(byDatabase.getValue()));
                    }
                }
                for (Pending reference : level) {
                    Key key = new Key(reference.type, reference.id);
                    Model model = loaded.get(key);
                    if (model == null) {
                        // the row does not exist: a model with only the id keeps the column value when the owner is saved
                        model = Model.tryNewInstance(reference.type, reference.database);
                        ((Serial) model).setId(reference.id);
                        loaded.put(key, model);
                    }
                    put(reference, model);
                }
            }
        } finally {
            depth--;
        }
    }

    /**
     * Reads the rows of some ids, {@link #BATCH} at a time; each row registers itself and notes its own references.
     *
     * @param type the model class
     * @param database the database
     * @param ids the ids
     * @throws Exception if a query fails
     */
    private void load(Class<? extends Model> type, Database database, List<Long> ids) throws Exception {
        for (int start = 0; start < ids.size(); start += BATCH) {
            List<Long> group = ids.subList(start, Math.min(ids.size(), start + BATCH));
            github.alexozk.database.query.QueryModel query = database.query((Class) type);
            query.whereIn("id", new ArrayList<>(group));
            for (Object model : query.tryGet()) {
                register((Model) model);
            }
        }
    }

    /**
     * Puts a loaded model where the reference was found.
     *
     * @param reference the reference
     * @param model the model
     * @throws IllegalAccessException if the field cannot be written
     */
    private static void put(Pending reference, Model model) throws IllegalAccessException {
        if (reference.index < 0) {
            ModelUtil.setField(reference.owner, reference.field, model);
            return;
        }
        Object holder = reference.field.get(reference.owner);
        if (holder instanceof List) {
            ((List) holder).set(reference.index, model);
        } else if (holder != null && holder.getClass().isArray()) {
            Array.set(holder, reference.index, model);
        }
    }
}
