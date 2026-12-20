package github.alexozk.database;

import github.alexozk.database.dialect.Dialect;
import github.alexozk.database.dialect.MySQLDialect;
import github.alexozk.database.dialect.PostgreSQLDialect;
import github.alexozk.database.dialect.SQLiteDialect;
import java.util.Arrays;
import java.util.List;

/** DDL types, identifier quoting and operator whitelists for the three dialects (no database needed). */
public final class DialectTest {

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("DialectTest");
        Dialect pg = new PostgreSQLDialect();
        Dialect my = new MySQLDialect();
        Dialect lite = new SQLiteDialect();

        t.equal(pg.carrot(), "\"", "PostgreSQL quotes identifiers with double quotes");
        t.equal(my.carrot(), "`", "MySQL quotes identifiers with backticks");
        t.equal(lite.carrot(), "\"", "SQLite quotes identifiers with double quotes");
        t.check(PostgreSQL.DIALECT instanceof PostgreSQLDialect && MySQL.DIALECT instanceof MySQLDialect
                && SQLite.DIALECT instanceof SQLiteDialect, "Each Database exposes its dialect singleton");

        types(t, pg, "VARCHAR(10)", "TEXT", "BOOLEAN", "INTEGER", "BIGINT", "SERIAL", "BIGSERIAL", "TIMESTAMP", "BYTEA");
        types(t, my, "VARCHAR(10)", "TEXT", "BOOLEAN", "INT", "BIGINT", "INT", "BIGINT", "DATETIME", "BLOB");
        types(t, lite, "VARCHAR(10)", "TEXT", "BOOLEAN", "INTEGER", "BIGINT", "INTEGER", "INTEGER", "DATETIME", "BLOB");
        // type comparison used by migrations: catalog type vs type generated from the model
        String[][] same = {
            {"character varying(255)", "VARCHAR(255)"}, {"timestamp without time zone", "TIMESTAMP"},
            {"double precision", "DOUBLE PRECISION"}, {"character(1)", "CHAR(1)"}, {"bytea", "BYTEA"},
            {"integer", "INTEGER"}, {"bigint", "BIGINT"}, {"numeric(10,2)", "DECIMAL(10,2)"}, {"boolean", "BOOLEAN"},
            {"time without time zone", "TIME"}, {"jsonb", "TEXT"}, {"timestamp(3) without time zone", "TIMESTAMP"}};
        for (String[] pair : same) {
            t.check(pg.sameType(pair[0], pair[1]), "PostgreSQL treats " + pair[0] + " as " + pair[1]);
        }
        String[][] different = {{"numeric", "DOUBLE PRECISION"}, {"character varying(20)", "VARCHAR(80)"},
            {"integer", "BIGINT"}, {"character varying(255)", "INTEGER"}, {"numeric(1000,0)", "DECIMAL(10,2)"}};
        for (String[] pair : different) {
            t.check(!pg.sameType(pair[0], pair[1]), "PostgreSQL changes " + pair[0] + " to " + pair[1]);
        }
        String[][] mySame = {{"int(11)", "INT"}, {"tinyint(1)", "BOOLEAN"}, {"decimal(10,0)", "NUMERIC"},
            {"double", "DOUBLE PRECISION"}, {"datetime", "DATETIME"}, {"bigint(20) unsigned", "BIGINT"},
            {"varchar(255)", "VARCHAR(255)"}, {"blob", "BLOB"}};
        for (String[] pair : mySame) {
            t.check(my.sameType(pair[0], pair[1]), "MySQL treats " + pair[0] + " as " + pair[1]);
        }
        t.check(!my.sameType("varchar(80)", "VARCHAR(255)"), "MySQL changes varchar(80) to VARCHAR(255)");
        t.check(!my.sameType("decimal(10,0)", "DOUBLE PRECISION"), "MySQL changes decimal(10,0) to DOUBLE PRECISION");
        t.check(lite.sameType("VARCHAR(20)", "VARCHAR(80)") && lite.sameType("INTEGER", "BIGINT")
                && lite.sameType("DATETIME", "BOOLEAN"), "SQLite compares type affinity only");
        t.check(!lite.sameType("NUMERIC", "DOUBLE PRECISION") && !lite.sameType("TEXT", "INTEGER"),
                "SQLite reports affinity changes");
        github.alexozk.database.migration.Table products = new github.alexozk.database.migration.Table("products",
                TestKit.memory());
        github.alexozk.database.migration.Column existing = new github.alexozk.database.migration.Column("price", "NUMERIC", my, true);
        existing.setTarget(new github.alexozk.database.migration.Column("price", "DOUBLE PRECISION", my, false).notnull()
                .defaultValue("0"));
        t.equal(java.util.Arrays.asList(my.changeColumnType(products, existing)),
                java.util.Arrays.asList("ALTER TABLE `products` MODIFY COLUMN `price` DOUBLE PRECISION NOT NULL DEFAULT 0"),
                "MySQL changes a type with MODIFY COLUMN and the model definition");
        t.equal(lite.changeColumnType(products, existing), null, "SQLite asks for a table rebuild");
        byte[] bytes = {0, 15, (byte) 0xAB, 39};
        t.equal(pg.binaryLiteral(bytes), "decode('000fab27', 'hex')", "PostgreSQL exports binary data with decode()");
        t.equal(my.binaryLiteral(bytes), "X'000fab27'", "MySQL exports binary data as X''");
        t.equal(lite.binaryLiteral(bytes), "X'000fab27'", "SQLite exports binary data as X''");
        t.equal(pg.stringLiteral("it's"), "'it''s'", "PostgreSQL string literal without backslash doubles quotes only");
        t.equal(pg.stringLiteral("it's \\"), "E'it''s \\\\'",
                "PostgreSQL string literal with a backslash is E'' with backslashes doubled (standard_conforming_strings off)");
        t.equal(pg.nonFiniteLiteral(Double.NaN), "'NaN'", "PostgreSQL exports NaN as 'NaN'");
        t.equal(pg.nonFiniteLiteral(Double.NEGATIVE_INFINITY), "'-Infinity'", "PostgreSQL exports -Infinity as '-Infinity'");
        t.equal(lite.nonFiniteLiteral(Double.POSITIVE_INFINITY), "9e999", "SQLite exports Infinity as 9e999");
        t.equal(lite.nonFiniteLiteral(Double.NaN), "null", "SQLite exports NaN as null (it stores NaN as NULL)");
        t.equal(my.nonFiniteLiteral(Double.NaN), "null", "MySQL exports NaN as null");
        t.equal(my.stringLiteral("it's \\"), "'it''s \\\\'", "MySQL string literal also doubles backslashes");
        t.equal(lite.stringLiteral("O'Brien"), "'O''Brien'", "SQLite string literal doubles quotes");
        for (Dialect d : new Dialect[]{pg, my, lite}) {
            t.equal(d.doublePrecision(), "DOUBLE PRECISION", d.getClass().getSimpleName() + " double/float type");
            String name = d.getClass().getSimpleName();
            t.equal(d.decimal(10, 2), "DECIMAL(10,2)", name + " decimal(10,2)");
            t.equal(d.numeric(8, 3), "NUMERIC(8,3)", name + " numeric(8,3)");
            t.equal(d.character(3), "CHAR(3)", name + " character(3)");
            t.equal(d.date(), "DATE", name + " date");
            t.equal(d.time(), "TIME", name + " time");
        }
        t.equal(pg.increment(), null, "PostgreSQL relies on SERIAL instead of an increment keyword");
        t.equal(my.increment(), "AUTO_INCREMENT", "MySQL increment keyword");
        t.equal(lite.increment(), "AUTOINCREMENT", "SQLite increment keyword");

        t.equal(pg.createDatabase("app"), "CREATE DATABASE \"app\"", "PostgreSQL createDatabase");
        t.equal(my.dropDatabase("app"), "DROP DATABASE `app`", "MySQL dropDatabase");
        t.equal(lite.createDatabase("app"), null, "SQLite has no CREATE DATABASE");
        t.equal(pg.dropTable("t"), "DROP TABLE IF EXISTS \"t\" CASCADE", "PostgreSQL dropTable cascades");
        t.equal(my.dropTable("t"), "DROP TABLE IF EXISTS `t`", "MySQL dropTable");
        t.equal(my.dropIndex("i", "t", "c"), "DROP INDEX `i` ON `t`", "MySQL dropIndex names the table");
        t.equal(lite.dropIndex("i", "t", "c"), "DROP INDEX \"i\"", "SQLite dropIndex");
        t.equal(pg.createIndex("ix", "t", "a", "b"), "CREATE INDEX \"ix\" ON \"t\"(\"a\", \"b\")", "Multi-column createIndex");
        t.equal(Dialect.quoteName(my, "we`ird"), "`we``ird`", "quoteName doubles the quote character");
        t.equal(Dialect.quoteName(pg, "we\"ird"), "\"we\"\"ird\"", "quoteName escapes double quotes");
        t.rejects(IllegalArgumentException.class, () -> Dialect.quoteName(pg, ""), "quoteName rejects empty names");
        t.rejects(IllegalArgumentException.class, () -> Dialect.quoteName(pg, "a\0b"), "quoteName rejects NUL");

        List<String> pgOps = Arrays.asList(pg.operators());
        List<String> myOps = Arrays.asList(my.operators());
        List<String> liteOps = Arrays.asList(lite.operators());
        for (String common : new String[]{"=", "<>", ">", "<", ">=", "<=", "LIKE", "NOT LIKE", "BETWEEN", "IS NULL", "IS NOT NULL", "IN", "NOT IN"}) {
            t.check(pgOps.contains(common) && myOps.contains(common) && liteOps.contains(common), "All dialects allow " + common);
        }
        t.check(pgOps.contains("ILIKE") && !myOps.contains("ILIKE") && !liteOps.contains("ILIKE"), "ILIKE is PostgreSQL-only");
        t.check(pg.allowsOperator("~*") && !my.allowsOperator("~*"), "Regex operators follow each dialect");
        t.check(liteOps.contains("GLOB") && !pgOps.contains("GLOB"), "GLOB is SQLite-only");
        t.check(myOps.contains("REGEXP") && liteOps.contains("REGEXP"), "REGEXP on MySQL and SQLite");
        t.equal(lite.normalizeOperator("  not like "), "NOT LIKE", "normalizeOperator trims and upper-cases");
        t.equal(pg.normalizeOperator("!="), "<>", "normalizeOperator maps != to <>");
        t.rejects(IllegalArgumentException.class, () -> lite.normalizeOperator("= 1; DROP TABLE x"), "normalizeOperator rejects unknown text");
        t.check(!pg.allowsOperator("UNION"), "allowsOperator(false) for SQL keywords");
        t.done();
    }

    private static void types(TestKit t, Dialect d, String varchar, String text, String bool, String integer, String bigint,
            String serial, String bigserial, String datetime, String bytes) {
        String name = d.getClass().getSimpleName();
        t.equal(d.varchar(10), varchar, name + " varchar(10)");
        t.equal(d.text(), text, name + " text");
        t.equal(d.booleano(), bool, name + " boolean");
        t.equal(d.integer(), integer, name + " integer");
        t.equal(d.bigint(), bigint, name + " bigint");
        t.equal(d.serial(), serial, name + " serial");
        t.equal(d.bigserial(), bigserial, name + " bigserial");
        t.equal(d.datetime(), datetime, name + " datetime");
        t.equal(d.byteArray(), bytes, name + " byteArray");
    }
}
