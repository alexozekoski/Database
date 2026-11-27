package github.alexozk.database;

import github.alexozk.database.query.CreatedClause;
import github.alexozk.database.query.Query;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;

/**
 * Differential testing of the query builder: hundreds of random WHERE / ORDER BY / LIMIT / OFFSET combinations are
 * executed against a real database and compared with an in-memory Java oracle that applies SQL semantics
 * (three-valued logic, AND before OR, empty IN lists, NULL ordering of the engine).
 *
 * <p>Run with no argument for SQLite, with {@code postgres} for PostgreSQL or with {@code mysql} for MySQL. The random seed is fixed
 * ({@code -Dtests.seed} overrides it) so every failure is reproducible.</p>
 */
public final class QueryDifferentialTest {

    private static final String TABLE = "diff_people";
    private static final String[] CITIES = {"Porto Alegre", "São Paulo", "Recife", "Curitiba", null};
    private static final String[] TAGS = {"alpha", "beta", "gamma", "delta", "alphabet", "theta"};
    private static final String[] NAMES = {"Ana", "ana", "O'Brien", "Zoë", "%percent", "under_score", "Bruno",
        "Carla", "Davi", "Elisa", "back\\slash", "日本"};
    private static final String[] NUM_OPS = {"=", "<>", "<", "<=", ">", ">="};

    /** One row of the dataset, mirrored in Java for the oracle. */
    static final class Row {

        int id;
        String name;
        Integer age;
        Double score;
        Boolean active;
        String city;
        String tag;

        Object get(String column) {
            switch (column) {
                case "id": return id;
                case "name": return name;
                case "age": return age;
                case "score": return score;
                case "active": return active;
                case "city": return city;
                case "tag": return tag;
                default: throw new IllegalArgumentException(column);
            }
        }
    }

    /** A WHERE expression node that can both render itself through the builder and evaluate a row. */
    interface Node {

        /** SQL three-valued result: TRUE, FALSE or {@code null} (UNKNOWN). */
        Boolean eval(Row row);

        void emit(Query<?> query, boolean or);

        String describe();
    }

    /** A single predicate with its AND and OR builder calls. */
    static final class Leaf implements Node {

        final String text;
        final Function<Row, Boolean> oracle;
        final java.util.function.Consumer<Query<?>> and;
        final java.util.function.Consumer<Query<?>> or;

        Leaf(String text, Function<Row, Boolean> oracle, java.util.function.Consumer<Query<?>> and,
                java.util.function.Consumer<Query<?>> or) {
            this.text = text;
            this.oracle = oracle;
            this.and = and;
            this.or = or;
        }

        @Override
        public Boolean eval(Row row) {
            return oracle.apply(row);
        }

        @Override
        public void emit(Query<?> query, boolean useOr) {
            (useOr ? or : and).accept(query);
        }

        @Override
        public String describe() {
            return text;
        }
    }

    /** A sequence of nodes joined by AND/OR; rendered inside parentheses unless it is the root. */
    static final class Group implements Node {

        final List<Node> nodes = new ArrayList<>();
        final List<Boolean> ors = new ArrayList<>();
        final boolean root;

        Group(boolean root) {
            this.root = root;
        }

        void add(boolean or, Node node) {
            ors.add(or);
            nodes.add(node);
        }

        @Override
        public Boolean eval(Row row) {
            Boolean result = Boolean.FALSE;
            Boolean current = nodes.get(0).eval(row);
            for (int i = 1; i < nodes.size(); i++) {
                Boolean value = nodes.get(i).eval(row);
                if (ors.get(i)) {
                    result = or3(result, current);
                    current = value;
                } else {
                    current = and3(current, value);
                }
            }
            return or3(result, current);
        }

        @Override
        public void emit(Query<?> query, boolean or) {
            if (!root) {
                query.openParentheses();
            }
            nodes.get(0).emit(query, or);
            for (int i = 1; i < nodes.size(); i++) {
                nodes.get(i).emit(query, ors.get(i));
            }
            if (!root) {
                query.closeParentheses();
            }
        }

        @Override
        public String describe() {
            StringBuilder sb = new StringBuilder(root ? "" : "(");
            for (int i = 0; i < nodes.size(); i++) {
                if (i > 0) {
                    sb.append(ors.get(i) ? " OR " : " AND ");
                }
                sb.append(nodes.get(i).describe());
            }
            return sb.append(root ? "" : ")").toString();
        }
    }

    private final TestKit t;
    private final Database db;
    private final boolean postgres;
    private final boolean mysql;
    private final Random random;
    private final List<Row> rows = new ArrayList<>();

    private QueryDifferentialTest(TestKit t, Database db, String target, long seed) {
        this.t = t;
        this.db = db;
        this.postgres = "postgres".equals(target);
        this.mysql = "mysql".equals(target);
        this.random = new Random(seed);
    }

    public static void main(String[] args) throws Exception {
        String target = TestKit.target(args);
        long seed = Long.getLong("tests.seed", 20261111L);
        TestKit t = new TestKit("QueryDifferentialTest " + target + " seed=" + seed);
        Database db = TestKit.open(args);
        QueryDifferentialTest test = new QueryDifferentialTest(t, db, target, seed);
        try {
            test.createDataset();
            test.helperMethods();
            test.randomFlat(300);
            test.randomGrouped(200);
            test.adjacentGroups();
            test.randomWrites(40);
        } finally {
            TestKit.quietly(() -> db.tryExecuteVoid("DROP TABLE IF EXISTS " + TABLE));
            db.tryDisconnect();
        }
        t.done();
    }

    // ------------------------------------------------------------------ dataset

    private void createDataset() throws Exception {
        db.tryExecuteVoid("DROP TABLE IF EXISTS " + TABLE);
        db.tryExecuteVoid("CREATE TABLE " + TABLE + " (id INTEGER PRIMARY KEY, name VARCHAR(50) NOT NULL,"
                + " age INTEGER, score DOUBLE PRECISION, active BOOLEAN, city VARCHAR(30), tag VARCHAR(30))"
                // the oracle compares text exactly; MySQL's default collation ignores case and accents
                + (mysql ? " DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_0900_bin" : ""));
        Random data = new Random(7);
        for (int id = 1; id <= 80; id++) {
            Row row = new Row();
            row.id = id;
            row.name = NAMES[data.nextInt(NAMES.length)];
            row.age = data.nextInt(100) < 15 ? null : data.nextInt(91);
            row.score = data.nextInt(100) < 15 ? null : (data.nextInt(45) - 4) * 0.25;
            row.active = data.nextInt(100) < 15 ? null : data.nextBoolean();
            row.city = CITIES[data.nextInt(CITIES.length)];
            row.tag = TAGS[data.nextInt(TAGS.length)];
            rows.add(row);
            db.tryExecuteUpdate("INSERT INTO " + TABLE + " (id, name, age, score, active, city, tag)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?)", row.id, row.name, row.age, row.score, row.active, row.city,
                    row.tag);
        }
        t.equal(db.query().table(TABLE).tryCount(), 80L, "Dataset of 80 rows inserted");
    }

    // ------------------------------------------------------------------ helper methods, one check each

    private void helperMethods() throws Exception {
        List<Integer> ages = Arrays.asList(10, 20, 30, 40, 50);
        Object[] agesArray = ages.toArray();
        Leaf never = cmp("id", "=", -1);

        helper("whereIn(col, List)", q -> q.whereIn("age", ages), r -> in(r.age, ages));
        helper("whereIn(col, Object[])", q -> q.whereIn("age", (Object) agesArray), r -> in(r.age, ages));
        helper("whereIn(col, int[])", q -> q.whereIn("age", new int[]{10, 20, 30, 40, 50}), r -> in(r.age, ages));
        helper("whereInValues(col, ...)", q -> q.whereInValues("age", agesArray), r -> in(r.age, ages));
        helper("where(col, List) becomes IN", q -> q.where("age", ages), r -> in(r.age, ages));
        helper("whereNotIn(col, List)", q -> q.whereNotIn("age", ages), r -> notIn(r.age, ages));
        helper("whereNotInValues(col, ...)", q -> q.whereNotInValues("age", agesArray), r -> notIn(r.age, ages));
        helper("whereIn with empty list matches nothing", q -> q.whereIn("age", Collections.emptyList()), r -> false);
        helper("whereNotIn with empty list matches everything",
                q -> q.whereNotIn("age", Collections.emptyList()), r -> true);

        helper("orWhereIn(col, List)", q -> { never.emit(q, false); q.orWhereIn("age", ages); },
                r -> in(r.age, ages));
        helper("orWhereInValues(col, ...)", q -> { never.emit(q, false); q.orWhereInValues("age", agesArray); },
                r -> in(r.age, ages));
        helper("orWhereValues(col, ...)", q -> { never.emit(q, false); q.orWhereValues("age", agesArray); },
                r -> in(r.age, ages));
        helper("orWhereNotIn(col, List)", q -> { never.emit(q, false); q.orWhereNotIn("age", ages); },
                r -> notIn(r.age, ages));
        helper("orWhereNotInValues(col, ...)",
                q -> { never.emit(q, false); q.orWhereNotInValues("age", agesArray); }, r -> notIn(r.age, ages));

        helper("between(col, a, b)", q -> q.between("score", 1.0, 5.5), r -> between(r.score, 1.0, 5.5));
        helper("orBetween(col, a, b)", q -> { never.emit(q, false); q.orBetween("score", 1.0, 5.5); },
                r -> between(r.score, 1.0, 5.5));
        helper("isNull(col)", q -> q.isNull("city"), r -> r.city == null);
        helper("orIsNull(col)", q -> { never.emit(q, false); q.orIsNull("city"); }, r -> r.city == null);
        helper("isNotNull(col)", q -> q.isNotNull("city"), r -> r.city != null);
        helper("orIsNotNull(col)", q -> { never.emit(q, false); q.orIsNotNull("city"); }, r -> r.city != null);
        helper("is(col, true)", q -> q.is("active", true), r -> Boolean.TRUE.equals(r.active));
        helper("is(col, false)", q -> q.is("active", false), r -> Boolean.FALSE.equals(r.active));
        helper("is(col, null)", q -> q.is("active", null), r -> r.active == null);
        helper("orIs(col, true) is joined with OR", q -> { never.emit(q, false); q.orIs("active", true); },
                r -> Boolean.TRUE.equals(r.active));
        helper("where(col, value)", q -> q.where("city", "Recife"), r -> eq(r.city, "Recife"));
        helper("orWhere(col, value)", q -> { never.emit(q, false); q.orWhere("city", "Recife"); },
                r -> eq(r.city, "Recife"));
        helper("where(col, op, value)", q -> q.where("age", ">=", 60), r -> cmp3(r.age, ">=", 60));
        helper("orWhere(col, op, value)", q -> { never.emit(q, false); q.orWhere("age", "<", 18); },
                r -> cmp3(r.age, "<", 18));
        helper("whereRaw with parameters", q -> q.whereRaw("COALESCE(age, ?) > ?", 0, 40),
                r -> (r.age == null ? 0 : r.age) > 40);
        helper("orWhereRaw with parameters",
                q -> { never.emit(q, false); q.orWhereRaw("COALESCE(age, ?) > ?", 0, 40); },
                r -> (r.age == null ? 0 : r.age) > 40);
        helper("where(CreatedClause) structured", q -> q.where(new CreatedClause("score", ">", 3.0)),
                r -> cmp3(r.score, ">", 3.0));
        helper("orWhere(CreatedClause.raw)",
                q -> { never.emit(q, false); q.orWhere(CreatedClause.raw("tag LIKE ?", "al%")); },
                r -> r.tag.startsWith("al"));
        helper("Strings with quotes and backslashes are matched exactly",
                q -> q.whereInValues("name", "O'Brien", "back\\slash"),
                r -> r.name.equals("O'Brien") || r.name.equals("back\\slash"));
        helper("LIKE wildcard characters inside data", q -> q.where("name", "LIKE", "\\%%"),
                r -> likeEscapedPercentPrefix(r.name));
    }

    /** Backslash is the default LIKE escape in PostgreSQL and MySQL but not in SQLite; all must at least run. */
    private Boolean likeEscapedPercentPrefix(String name) {
        return postgres || mysql ? name.startsWith("%") : name.startsWith("\\");
    }

    private void helper(String label, java.util.function.Consumer<Query<?>> build, Function<Row, Boolean> oracle) {
        Query<?> query = db.query().table(TABLE);
        build.accept(query);
        compare(label, query, row -> oracle.apply(row), null, false, null, null, true);
    }

    // ------------------------------------------------------------------ random expressions

    private void randomFlat(int cases) throws Exception {
        int mismatches = 0;
        for (int i = 0; i < cases; i++) {
            Group root = new Group(true);
            int size = 1 + random.nextInt(5);
            for (int j = 0; j < size; j++) {
                root.add(random.nextInt(3) == 0, randomLeaf());
            }
            mismatches += randomCase("flat #" + i, root) ? 0 : 1;
        }
        t.check(mismatches == 0, cases + " random flat WHERE/ORDER/LIMIT queries match the oracle"
                + (mismatches == 0 ? "" : " | mismatches=" + mismatches));
    }

    private void randomGrouped(int cases) throws Exception {
        int mismatches = 0;
        for (int i = 0; i < cases; i++) {
            mismatches += randomCase("grouped #" + i, randomGroup(true, 0)) ? 0 : 1;
        }
        t.check(mismatches == 0, cases + " random queries with (non-adjacent) nested groups match the oracle"
                + (mismatches == 0 ? "" : " | mismatches=" + mismatches));
    }

    /**
     * Builds a group whose sub-groups are never adjacent: a leaf always separates two groups, so the result does not
     * depend on the adjacent-group behaviour checked in {@link #adjacentGroups()}.
     */
    private Group randomGroup(boolean root, int depth) {
        Group group = new Group(root);
        int size = 2 + random.nextInt(3);
        boolean lastWasGroup = false;
        for (int j = 0; j < size; j++) {
            boolean makeGroup = depth < 2 && !lastWasGroup && j > 0 && random.nextInt(3) == 0;
            Node node = makeGroup ? randomGroup(false, depth + 1) : randomLeaf();
            group.add(random.nextInt(2) == 0, node);
            lastWasGroup = makeGroup;
        }
        return group;
    }

    private boolean randomCase(String label, Group root) throws Exception {
        String orderColumn = null;
        boolean desc = random.nextBoolean();
        if (random.nextInt(3) > 0) {
            orderColumn = random.nextBoolean() ? "age" : "score";
        }
        Long limit = random.nextInt(3) == 0 ? (long) random.nextInt(15) : null;
        Long offset = random.nextInt(3) == 0 ? (long) random.nextInt(30) : null;
        Query<?> query = db.query().table(TABLE);
        root.emit(query, false);
        return compare(label + " " + root.describe(), query, root::eval, orderColumn, desc, limit, offset, false);
    }

    private Leaf randomLeaf() {
        switch (random.nextInt(11)) {
            case 0: {
                String column = random.nextBoolean() ? "age" : "score";
                return cmp(column, NUM_OPS[random.nextInt(NUM_OPS.length)], value(column));
            }
            case 1: {
                String column = new String[]{"city", "tag", "name", "active"}[random.nextInt(4)];
                Object value = value(column);
                return new Leaf(column + " = " + value, r -> eq(r.get(column), value),
                        q -> q.where(column, value), q -> q.orWhere(column, value));
            }
            case 2:
            case 3: {
                String column = new String[]{"age", "city", "tag", "id"}[random.nextInt(4)];
                List<Object> values = values(column);
                boolean not = random.nextBoolean();
                int variant = random.nextInt(3);
                String text = column + (not ? " NOT IN " : " IN ") + values;
                Function<Row, Boolean> oracle = r -> not ? notIn(r.get(column), values) : in(r.get(column), values);
                if (not) {
                    return new Leaf(text, oracle, q -> {
                        if (variant == 0) {
                            q.whereNotIn(column, values);
                        } else if (variant == 1) {
                            q.whereNotInValues(column, values.toArray());
                        } else {
                            q.where(column, "NOT IN", values);
                        }
                    }, q -> q.orWhere(column, "NOT IN", values));
                }
                return new Leaf(text, oracle, q -> {
                    if (variant == 0) {
                        q.whereIn(column, values);
                    } else if (variant == 1) {
                        q.whereInValues(column, values.toArray());
                    } else {
                        q.where(column, values);
                    }
                }, q -> {
                    if (variant == 0) {
                        q.orWhereInValues(column, values.toArray());
                    } else {
                        q.orWhere(column, "IN", values);
                    }
                });
            }
            case 4: {
                double a = (random.nextInt(30) - 4) * 0.25;
                double b = a + random.nextInt(20) * 0.25;
                return new Leaf("score BETWEEN " + a + " AND " + b, r -> between(r.score, a, b),
                        q -> q.between("score", a, b), q -> q.orBetween("score", a, b));
            }
            case 5: {
                String column = new String[]{"age", "score", "city", "active"}[random.nextInt(4)];
                if (random.nextBoolean()) {
                    return new Leaf(column + " IS NULL", r -> r.get(column) == null,
                            q -> q.isNull(column), q -> q.orIsNull(column));
                }
                return new Leaf(column + " IS NOT NULL", r -> r.get(column) != null,
                        q -> q.isNotNull(column), q -> q.orIsNotNull(column));
            }
            case 6: {
                Boolean value = random.nextInt(3) == 0 ? null : random.nextBoolean();
                return new Leaf("active IS " + value, r -> Objects.equals(r.active, value),
                        q -> q.is("active", value), q -> q.orWhere("active", "IS", value));
            }
            case 7: {
                String pattern = new String[]{"al%", "%ta", "%a%", "_eta", "alpha", "%"}[random.nextInt(6)];
                boolean not = random.nextInt(4) == 0;
                String op = not ? "NOT LIKE" : "LIKE";
                return new Leaf("tag " + op + " " + pattern, r -> like(r.tag, pattern) != not,
                        q -> q.where("tag", op, pattern), q -> q.orWhere("tag", op, pattern));
            }
            case 8: {
                int fallback = random.nextInt(50);
                int limit = random.nextInt(90);
                return new Leaf("COALESCE(age, " + fallback + ") > " + limit,
                        r -> (r.age == null ? fallback : r.age) > limit,
                        q -> q.whereRaw("COALESCE(age, ?) > ?", fallback, limit),
                        q -> q.orWhereRaw("COALESCE(age, ?) > ?", fallback, limit));
            }
            case 9: {
                int value = random.nextInt(91);
                String op = NUM_OPS[random.nextInt(NUM_OPS.length)];
                return new Leaf("clause age " + op + " " + value, r -> cmp3(r.age, op, value),
                        q -> q.where(new CreatedClause("age", op, value)),
                        q -> q.orWhere(new CreatedClause("age", op, value)));
            }
            default: {
                int value = 1 + random.nextInt(85);
                String op = NUM_OPS[random.nextInt(NUM_OPS.length)];
                return cmp("id", op, value);
            }
        }
    }

    private Leaf cmp(String column, String op, Object value) {
        return new Leaf(column + " " + op + " " + value, r -> cmp3(r.get(column), op, value),
                q -> q.where(column, op, value), q -> q.orWhere(column, op, value));
    }

    private Object value(String column) {
        switch (column) {
            case "age": return random.nextInt(97) - 1;
            case "score": return (random.nextInt(50) - 6) * 0.25;
            case "id": return 1 + random.nextInt(85);
            case "city": return new String[]{"Porto Alegre", "São Paulo", "Recife", "Lisboa"}[random.nextInt(4)];
            case "tag": return TAGS[random.nextInt(TAGS.length)];
            case "name": return NAMES[random.nextInt(NAMES.length)];
            case "active": return random.nextBoolean();
            default: throw new IllegalArgumentException(column);
        }
    }

    private List<Object> values(String column) {
        int size = random.nextInt(5);
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < size; i++) {
            list.add(value(column));
        }
        return list;
    }

    // ------------------------------------------------------------------ adjacent groups

    private void adjacentGroups() throws Exception {
        Query<?> query = db.query().table(TABLE)
                .openParentheses().where("city", "Recife").orWhere("city", "Curitiba").closeParentheses()
                .openParentheses().where("active", true).orWhere("age", ">", 60).closeParentheses();
        compare("(city = Recife OR city = Curitiba) AND (active = true OR age > 60): adjacent groups keep their"
                + " own parentheses", query,
                r -> and3(or3(eq(r.city, "Recife"), eq(r.city, "Curitiba")),
                        or3(eq(r.active, true), cmp3(r.age, ">", 60))), null, false, null, null, true);

        Query<?> nested = db.query().table(TABLE).where("id", ">", 0)
                .openParentheses()
                .openParentheses().where("tag", "alpha").orWhere("tag", "beta").closeParentheses()
                .openParentheses().where("score", ">", 2.0).orIsNull("score").closeParentheses()
                .closeParentheses();
        compare("id > 0 AND ((tag = alpha OR tag = beta) AND (score > 2 OR score IS NULL)): nested adjacent groups",
                nested, r -> and3(cmp3(r.id, ">", 0), and3(or3(eq(r.tag, "alpha"), eq(r.tag, "beta")),
                        or3(cmp3(r.score, ">", 2.0), r.score == null))), null, false, null, null, true);
    }

    // ------------------------------------------------------------------ UPDATE / DELETE with random filters

    private void randomWrites(int cases) throws Exception {
        int mismatches = 0;
        for (int i = 0; i < cases; i++) {
            Group root = random.nextBoolean() ? randomGroup(true, 1) : flat();
            boolean delete = random.nextBoolean();
            Set<Integer> expected = new HashSet<>();
            for (Row row : rows) {
                if (Boolean.TRUE.equals(root.eval(row))) {
                    expected.add(row.id);
                }
            }
            final String label = (delete ? "DELETE " : "UPDATE ") + "#" + i + " " + root.describe();
            final long[] affected = {-2};
            final Set<Integer> touched = new HashSet<>();
            final String[] sql = {""};
            try {
                db.executeTransaction(d -> {
                    Query<?> write = d.query().table(TABLE);
                    root.emit(write, false);
                    if (delete) {
                        sql[0] = write.toString('D') + " " + Arrays.toString(write.buildParam('D'));
                        affected[0] = write.tryExecuteDelete();
                        Set<Integer> left = ids(d.query().table(TABLE).select("id"));
                        for (Row row : rows) {
                            if (!left.contains(row.id)) {
                                touched.add(row.id);
                            }
                        }
                    } else {
                        write.set("tag", "touched");
                        sql[0] = write.toString('U') + " " + Arrays.toString(write.buildParam('U'));
                        affected[0] = write.tryExecuteUpdate();
                        touched.addAll(ids(d.query().table(TABLE).select("id").where("tag", "touched")));
                    }
                    throw new RollbackSignal();
                });
            } catch (RollbackSignal expectedRollback) {
                // the transaction is always rolled back so the dataset stays intact
            } catch (Exception error) {
                mismatches++;
                System.out.println("  " + label + " -> " + error + " | SQL " + sql[0]);
                continue;
            }
            if (affected[0] != expected.size() || !touched.equals(expected)) {
                mismatches++;
                if (mismatches <= 3) {
                    System.out.println("  " + label + " | affected=" + affected[0] + " expected=" + expected.size()
                            + " | SQL " + sql[0]);
                }
            }
        }
        t.check(mismatches == 0, cases + " random UPDATE/DELETE filters touch exactly the expected rows"
                + (mismatches == 0 ? "" : " | mismatches=" + mismatches));
        t.equal(db.query().table(TABLE).tryCount(), 80L, "Rolled back writes leave all 80 rows");
        t.equal(db.query().table(TABLE).where("tag", "touched").tryCount(), 0L, "Rolled back UPDATEs left no trace");
    }

    private Group flat() {
        Group root = new Group(true);
        int size = 1 + random.nextInt(4);
        for (int j = 0; j < size; j++) {
            root.add(random.nextInt(3) == 0, randomLeaf());
        }
        return root;
    }

    /** Thrown inside a transaction to force a rollback. */
    static final class RollbackSignal extends RuntimeException {

        RollbackSignal() {
            super("rollback", null, false, false);
        }
    }

    // ------------------------------------------------------------------ comparison

    private boolean compare(String label, Query<?> filtered, Function<Row, Boolean> oracle, String orderColumn,
            boolean desc, Long limit, Long offset, boolean reportEach) {
        List<Row> expected = new ArrayList<>();
        for (Row row : rows) {
            if (Boolean.TRUE.equals(oracle.apply(row))) {
                expected.add(row);
            }
        }
        long expectedCount = expected.size();
        Set<String> cities = new HashSet<>();
        for (Row row : expected) {
            if (row.city != null) {
                cities.add(row.city);
            }
        }
        expected.sort(ordering(orderColumn, desc));
        int from = offset == null ? 0 : (int) Math.min(offset, expected.size());
        int to = limit == null ? expected.size() : (int) Math.min(expected.size(), from + limit);
        List<Integer> expectedIds = new ArrayList<>();
        for (Row row : expected.subList(from, to)) {
            expectedIds.add(row.id);
        }

        String sql = filtered.toString('S') + " " + Arrays.deepToString(filtered.buildParam('S'));
        String problem = null;
        try {
            long count = filtered.tryCount();
            if (count != expectedCount) {
                problem = "count=" + count + " expected=" + expectedCount;
            }
            long distinct = filtered.tryCountDistinct("city");
            if (problem == null && distinct != cities.size()) {
                problem = "countDistinct(city)=" + distinct + " expected=" + cities.size();
            }
            filtered.select("id");
            if (orderColumn != null) {
                filtered.orderBy(orderColumn, desc ? "DESC" : "ASC");
            }
            filtered.orderByAsc("id");
            if (limit != null) {
                filtered.limit(limit);
            }
            if (offset != null) {
                filtered.offset(offset);
            }
            sql = filtered.toString('S') + " " + Arrays.deepToString(filtered.buildParam('S'));
            List<Integer> actual = idList(filtered);
            if (problem == null && !actual.equals(expectedIds)) {
                problem = "ids=" + actual + " expected=" + expectedIds;
            }
        } catch (Exception error) {
            problem = "threw " + error;
        }
        if (reportEach) {
            t.check(problem == null, label + (problem == null ? "" : " | " + problem + " | SQL " + sql));
        } else if (problem != null) {
            System.out.println("  MISMATCH " + label + " | " + problem + " | SQL " + sql);
        }
        return problem == null;
    }

    /** Engine NULL ordering: PostgreSQL puts NULLs last in ASC, SQLite first. */
    private Comparator<Row> ordering(String column, boolean desc) {
        Comparator<Row> byId = Comparator.comparingInt(r -> r.id);
        if (column == null) {
            return byId;
        }
        Comparator<Row> byValue = (a, b) -> {
            Double x = a.get(column) == null ? null : ((Number) a.get(column)).doubleValue();
            Double y = b.get(column) == null ? null : ((Number) b.get(column)).doubleValue();
            if (x == null && y == null) {
                return 0;
            }
            boolean nullsFirst = postgres == desc;
            if (x == null) {
                return nullsFirst ? -1 : 1;
            }
            if (y == null) {
                return nullsFirst ? 1 : -1;
            }
            return desc ? Double.compare(y, x) : Double.compare(x, y);
        };
        return byValue.thenComparing(byId);
    }

    private static List<Integer> idList(Query<?> query) throws Exception {
        List<Integer> ids = new ArrayList<>();
        query.tryExecuteSelect(rs -> {
            while (rs.next()) {
                ids.add(rs.getInt(1));
            }
        });
        return ids;
    }

    private static Set<Integer> ids(Query<?> query) throws Exception {
        return new HashSet<>(idList(query));
    }

    // ------------------------------------------------------------------ SQL semantics helpers

    static Boolean and3(Boolean a, Boolean b) {
        if (Boolean.FALSE.equals(a) || Boolean.FALSE.equals(b)) {
            return false;
        }
        return a == null || b == null ? null : true;
    }

    static Boolean or3(Boolean a, Boolean b) {
        if (Boolean.TRUE.equals(a) || Boolean.TRUE.equals(b)) {
            return true;
        }
        return a == null || b == null ? null : false;
    }

    static Boolean eq(Object field, Object value) {
        if (field == null || value == null) {
            return null;
        }
        if (field instanceof Number && value instanceof Number) {
            return ((Number) field).doubleValue() == ((Number) value).doubleValue();
        }
        return field.equals(value);
    }

    static Boolean cmp3(Object field, String op, Object value) {
        if (field == null || value == null) {
            return null;
        }
        if (!(field instanceof Number)) {
            int c = field.equals(value) ? 0 : 1;
            return "=".equals(op) ? c == 0 : "<>".equals(op) ? c != 0 : null;
        }
        int c = Double.compare(((Number) field).doubleValue(), ((Number) value).doubleValue());
        switch (op) {
            case "=": return c == 0;
            case "<>": return c != 0;
            case "<": return c < 0;
            case "<=": return c <= 0;
            case ">": return c > 0;
            case ">=": return c >= 0;
            default: throw new IllegalArgumentException(op);
        }
    }

    static Boolean in(Object field, List<?> values) {
        if (values.isEmpty()) {
            return false;
        }
        if (field == null) {
            return null;
        }
        for (Object value : values) {
            if (Boolean.TRUE.equals(eq(field, value))) {
                return true;
            }
        }
        return false;
    }

    static Boolean notIn(Object field, List<?> values) {
        if (values.isEmpty()) {
            return true;
        }
        Boolean in = in(field, values);
        return in == null ? null : !in;
    }

    static Boolean between(Double field, double a, double b) {
        return field == null ? null : field >= a && field <= b;
    }

    static boolean like(String value, String pattern) {
        StringBuilder regex = new StringBuilder();
        for (char c : pattern.toCharArray()) {
            regex.append(c == '%' ? ".*" : c == '_' ? "." : java.util.regex.Pattern.quote(String.valueOf(c)));
        }
        return value.matches(regex.toString());
    }
}
