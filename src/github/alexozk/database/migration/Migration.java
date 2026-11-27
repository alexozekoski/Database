package github.alexozk.database.migration;

import github.alexozk.database.Database;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelUtil;
import java.lang.reflect.Field;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Applies model classes to the database schema.
 *
 * <p>For each model, the table is created when missing (then {@link Seeder#onCreateTable(Database)} runs), new
 * fields become new columns, fields with {@code oldValue} are renamed, requested indexes are created and, unless
 * disabled, columns of removed fields are dropped.</p>
 *
 * <p>The order of the models does not matter: they are sorted by their foreign keys
 * ({@link #sortByDependencies(List)}), so a referenced table is created before the tables that point at it and
 * dropped after them.</p>
 *
 * <pre>{@code
 * Migration.migrate(db, User.class, Team.class);
 * Migration.migrate(db, true, false, User.class);   // never drop columns
 * }</pre>
 *
 * @author alexo
 */
public abstract class Migration {

    /**
     * Not meant to be created: every method is static.
     */
    public Migration() {
    }

    /**
     * Creates or updates the tables of the models, dropping removed columns.
     *
     * @param database the database
     * @param models the annotated model classes, in any order
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public static void migrate(Database database, List<Class<? extends Model>> models) throws SQLException, Exception {
        migrate(database, true, true, models);
    }

    /**
     * Creates or updates the tables of the models, dropping removed columns.
     *
     * @param database the database
     * @param models the annotated model classes, in any order
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public static void migrate(Database database, Class<? extends Model>... models) throws SQLException, Exception {
        migrate(database, true, true, Arrays.asList(models));
    }

    /**
     * Creates or updates the tables of the models, referenced tables first.
     *
     * @param database the database
     * @param alterCols rename and add columns, change types and flags, create missing indexes and drop the indexes
     * removed from the model
     * @param dropCold drop the columns of removed fields
     * @param models the annotated model classes, in any order
     * @throws IllegalArgumentException if a model has no {@code @Table} (checked before anything runs)
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public static void migrate(Database database, boolean alterCols, boolean dropCold, List<Class<? extends Model>> models) throws SQLException, Exception {
        for (Class<? extends Model> classe : models) {
            if (ModelUtil.getTable(classe) == null) {
                throw new IllegalArgumentException(classe.getName() + " has no @Table: only models with @Table can be migrated");
            }
        }
        for (Class<? extends Model> classe : sortByDependencies(models)) {
            char result = database.migrate(classe, alterCols, dropCold).update(true, alterCols, dropCold);
            if (result == 'C' && Seeder.class.isAssignableFrom(classe)) {
                Seeder model = (Seeder) Model.newInstance(classe, database);
                model.onCreateTable(database);
            }
        }
    }

    /**
     * Creates or updates the tables of the models, referenced tables first.
     *
     * @param database the database
     * @param alterCols rename and add columns, change types and flags, and create missing indexes
     * @param dropCold drop the columns of removed fields
     * @param models the annotated model classes, in any order
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public static void migrate(Database database, boolean alterCols, boolean dropCold, Class<? extends Model>... models) throws SQLException, Exception {
        migrate(database, alterCols, dropCold, Arrays.asList(models));
    }

    /**
     * Drops and recreates the tables of the models, including indexes and seed data. <b>Existing rows are lost.</b>
     *
     * @param database the database
     * @param models the annotated model classes, in any order
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public static void recreate(Database database, List<Class<? extends Model>> models) throws SQLException, Exception {
        drop(database, models);
        migrate(database, true, true, models);
    }

    /**
     * Drops and recreates the tables of the models. <b>Existing rows are lost.</b>
     *
     * @param database the database
     * @param models the annotated model classes, in any order
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public static void recreate(Database database, Class<? extends Model>... models) throws SQLException, Exception {
        recreate(database, Arrays.asList(models));
    }

    /**
     * Drops the tables of the models, the tables that point at others first. All the tables are dropped in one schema
     * change ({@link Database#tryExecuteSchemaChange(List)}): if one cannot be dropped none is, and on SQLite foreign
     * keys are suspended meanwhile, so even tables that reference each other can be dropped.
     *
     * @param database the database
     * @param models the annotated model classes, in any order
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public static void drop(Database database, List<Class<? extends Model>> models) throws SQLException, Exception {
        List<Class<? extends Model>> ordered = new ArrayList<>(sortByDependencies(models));
        Collections.reverse(ordered);
        List<String> statements = new ArrayList<>();
        for (Class<? extends Model> classe : ordered) {
            String table = ModelUtil.getTable(classe);
            if (table == null) {
                throw new IllegalArgumentException(classe.getName() + " has no @Table");
            }
            statements.add(database.getDialect().dropTable(table));
        }
        if (!statements.isEmpty()) {
            database.tryExecuteSchemaChange(statements);
        }
    }

    /**
     * Drops the tables of the models, the tables that point at others first (see {@link #drop(Database, List)}).
     *
     * @param database the database
     * @param models the annotated model classes, in any order
     * @throws SQLException if a statement fails
     * @throws Exception on any other failure
     */
    public static void drop(Database database, Class<? extends Model>... models) throws SQLException, Exception {
        drop(database, Arrays.asList(models));
    }

    /**
     * Orders models so that every model comes after the models whose tables it references through foreign keys
     * ({@code foreign} or {@code foreignKey} on {@code @Column}). Models without such a relation keep the order of the
     * list; a reference to the model's own table is ignored, and models that reference each other in a cycle keep
     * their relative order.
     *
     * @param models the model classes
     * @return a new list, referenced models first
     */
    public static List<Class<? extends Model>> sortByDependencies(List<Class<? extends Model>> models) {
        List<Class<? extends Model>> pending = new ArrayList<>(new LinkedHashSet<>(models));
        List<Class<? extends Model>> sorted = new ArrayList<>(pending.size());
        Set<String> placed = new java.util.HashSet<>();
        while (!pending.isEmpty()) {
            Class<? extends Model> next = null;
            for (Class<? extends Model> candidate : pending) {
                if (ready(candidate, pending, placed)) {
                    next = candidate;
                    break;
                }
            }
            if (next == null) {
                next = pending.get(0); // a cycle: keep the given order
            }
            pending.remove(next);
            sorted.add(next);
            String table = ModelUtil.getTable(next);
            if (table != null) {
                placed.add(table.toLowerCase(java.util.Locale.ROOT));
            }
        }
        return sorted;
    }

    /**
     * Whether every table the model references, among the pending models, is already placed.
     *
     * @param model the model to place
     * @param pending the models not placed yet
     * @param placed the tables already placed
     * @return whether every table the model references among the pending models is already placed
     */
    private static boolean ready(Class<? extends Model> model, List<Class<? extends Model>> pending, Set<String> placed) {
        String own = ModelUtil.getTable(model);
        for (String referenced : referencedTables(model)) {
            if (referenced.equalsIgnoreCase(own) || placed.contains(referenced.toLowerCase(java.util.Locale.ROOT))) {
                continue;
            }
            for (Class<? extends Model> other : pending) {
                if (other != model && referenced.equalsIgnoreCase(ModelUtil.getTable(other))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Tables the model references through foreign keys.
     *
     * @param model the model
     * @return the tables its foreign keys reference
     */
    private static List<String> referencedTables(Class<? extends Model> model) {
        List<String> tables = new ArrayList<>();
        for (Field field : ModelUtil.getAllColumns(model)) {
            Column column = field.getAnnotation(Column.class);
            if (column != null && ModelUtil.isForeign(column)) {
                String table = ModelUtil.getForeignTable(column);
                if (table != null) {
                    tables.add(table);
                }
            }
        }
        return tables;
    }
}
