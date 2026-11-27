package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.validation.Invalid;
import github.alexozk.database.validation.PrimitiveValidation;
import github.alexozk.database.validation.Validation;
import github.alexozk.database.validation.Validator;
import github.alexozk.database.validation.primitive.ValidationCharacter;
import github.alexozk.database.validation.primitive.ValidationCustom;
import github.alexozk.database.validation.primitive.ValidationDouble;
import github.alexozk.database.validation.primitive.ValidationLong;
import github.alexozk.database.validation.primitive.ValidationString;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Validation paths the basic suite does not reach: nested models, every element of arrays and lists, foreign keys
 * checked against the database, value lists and ranges for {@code double} and {@code char}, size limits written
 * with units, the {@link Validator} accessors seen from a custom rule, and {@link Invalid}.
 */
public final class ValidationEdgeTest {

    @Table("ve_teams")
    public static class Team extends ModelSerial<Team> {

        @Column(value = "name", notnull = true) public String name;
    }

    /** Stored as JSON inside the order: validated as a nested model. */
    public static class Address extends Model<Address> {

        @Column(value = "street", notnull = true) public String street;
        @ValidationString(max = 5)
        @Column("zip") public String zip;
    }

    /** Remembers what the validator exposed to the rule. */
    public static class Spy implements Validation<Order, Object> {

        static Model model;
        static Field field;
        static Column column;

        @Override
        public void valid(Order order, Field field, Column column, Object value, Validator validator) {
            Spy.model = validator.getModel();
            Spy.field = validator.getField();
            Spy.column = validator.getColumn();
            if ("bad".equals(value)) {
                validator.addInvalid(new Invalid(Invalid.CODE_INVALID_VALUE, "bad value", new JsonPrimitive("hint")));
            }
        }
    }

    @Table("ve_orders")
    public static class Order extends ModelSerial<Order> {

        @Column(value = "team_id", foreign = "ve_teams", key = "id", notnull = true) public Long teamId;
        @Column("address") public Address address;
        @ValidationString(max = 3)
        @Column("codes") public String[] codes;
        @ValidationString(value = {"red", "blue"})
        @Column(value = "colors", listType = String.class) public List<String> colors;
        @ValidationDouble(value = {1.5, 2.5})
        @Column("ratio") public Double ratio;
        @ValidationDouble(min = 0, max = 10)
        @Column("score") public Double score;
        @ValidationCharacter(value = {'x', 'y'})
        @Column("grade") public Character grade;
        @ValidationCharacter(min = 'b')
        @Column("initial") public Character initial;
        @ValidationLong(minVolume = "1k", maxVolume = "2MB")
        @Column("size") public Long size;
        @ValidationCustom(Spy.class)
        @Column("note") public String note;
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ValidationEdgeTest");
        Database db = TestKit.memory();
        try {
            Migration.migrate(db, Team.class, Order.class);
            Team team = new Team();
            team.setDatabase(db);
            team.name = "core";
            team.tryInsert();

            Order valid = order(db, team.getId());
            t.equal(valid.validate(), null, "an order that follows every rule has no errors");

            foreignKeys(t, db, team);
            nested(t, db, team);
            elements(t, db, team);
            primitives(t, db, team);
            volumes(t);
            custom(t, db, team);
            invalidObject(t);
        } finally {
            db.tryDisconnect();
        }
        t.done();
    }

    private static Order order(Database db, Long teamId) {
        Order order = new Order();
        order.setDatabase(db);
        order.teamId = teamId;
        order.codes = new String[]{"a", "bc"};
        order.colors = new ArrayList<>(Arrays.asList("red"));
        order.ratio = 2.5;
        order.score = 5.0;
        order.grade = 'x';
        order.initial = 'c';
        order.size = 4096L;
        order.note = "fine";
        return order;
    }

    private static boolean hasCode(JsonObject errors, String column, int code) {
        if (errors == null || !errors.has(column) || !errors.get(column).isJsonArray()) {
            return false;
        }
        for (JsonElement item : errors.getAsJsonArray(column)) {
            if (item.getAsJsonObject().get("code").getAsInt() == code) {
                return true;
            }
        }
        return false;
    }

    private static void foreignKeys(TestKit t, Database db, Team team) throws Exception {
        Order missing = order(db, 999_999L);
        t.check(hasCode(missing.validate(), "team_id", Invalid.CODE_FOREIGN_KEY),
                "a notnull foreign key that does not exist -> CODE_FOREIGN_KEY");
        Order empty = order(db, null);
        t.check(hasCode(empty.validate(), "team_id", Invalid.CODE_REQUIRED), "a null notnull foreign key -> CODE_REQUIRED");
        Order saved = order(db, team.getId());
        saved.tryInsert();
        t.equal(saved.validate(), null, "a saved order pointing at an existing team is valid");
        db.tryExecuteUpdate("DELETE FROM ve_orders");
    }

    private static void nested(TestKit t, Database db, Team team) {
        Order order = order(db, team.getId());
        order.address = new Address();
        order.address.zip = "123456";
        JsonObject errors = order.validate();
        t.check(errors != null && errors.has("address") && errors.get("address").isJsonObject(),
                "errors of a nested model are reported under its column as an object");
        JsonObject nested = errors == null ? null : errors.getAsJsonObject("address");
        t.check(hasCode(nested, "street", Invalid.CODE_REQUIRED), "nested notnull -> CODE_REQUIRED");
        t.check(hasCode(nested, "zip", Invalid.CODE_MAX_LENGTH), "nested @ValidationString(max) -> CODE_MAX_LENGTH");

        JsonObject onlyZip = order.validate("address", "address.zip");
        JsonObject onlyZipNested = onlyZip == null ? null : onlyZip.getAsJsonObject("address");
        t.check(onlyZipNested != null && onlyZipNested.has("zip") && !onlyZipNested.has("street"),
                "validate(\"address\", \"address.zip\") checks only that nested column");
        order.address.street = "Main";
        order.address.zip = "12345";
        t.equal(order.validate(), null, "a valid nested model adds no errors");
    }

    private static void elements(TestKit t, Database db, Team team) {
        Order order = order(db, team.getId());
        order.codes = new String[]{"ok", "toolong"};
        order.colors = new ArrayList<>(Arrays.asList("red", "green"));
        JsonObject errors = order.validate();
        t.check(hasCode(errors, "codes", Invalid.CODE_MAX_LENGTH), "every element of a String[] is validated");
        t.check(errors != null && errors.has("colors"), "every element of a List<String> is validated");
        order.codes = new String[0];
        order.colors = new ArrayList<>();
        t.equal(order.validate(), null, "empty arrays and lists are valid");
    }

    private static void primitives(TestKit t, Database db, Team team) {
        Order order = order(db, team.getId());
        order.ratio = 2.0;
        order.grade = 'z';
        order.score = 10.5;
        order.initial = 'a';
        JsonObject errors = order.validate();
        t.check(hasCode(errors, "ratio", Invalid.CODE_NOT_EXISTS), "@ValidationDouble(value) rejects a value outside the list");
        t.check(hasCode(errors, "grade", Invalid.CODE_NOT_EXISTS), "@ValidationCharacter(value) rejects a value outside the list");
        t.check(hasCode(errors, "score", Invalid.CODE_MAX_VALUE), "@ValidationDouble(max) -> CODE_MAX_VALUE");
        t.check(hasCode(errors, "initial", Invalid.CODE_MIN_VALUE), "@ValidationCharacter(min) -> CODE_MIN_VALUE");
        order.score = -0.5;
        t.check(hasCode(order.validate(), "score", Invalid.CODE_MIN_VALUE), "@ValidationDouble(min) -> CODE_MIN_VALUE");

        order = order(db, team.getId());
        order.size = 512L;
        t.check(hasCode(order.validate(), "size", Invalid.CODE_MIN_VALUE), "@ValidationLong(minVolume = \"1k\") rejects 512");
        order.size = 3L * 1024 * 1024;
        t.check(hasCode(order.validate(), "size", Invalid.CODE_MAX_VALUE), "@ValidationLong(maxVolume = \"2MB\") rejects 3 MiB");
        order.size = 2L * 1024 * 1024;
        t.equal(order.validate(), null, "2 MiB is inside maxVolume = \"2MB\"");
    }

    private static void volumes(TestKit t) {
        Object[][] cases = {{"512", 512L}, {"512b", 512L}, {"10k", 10240L}, {"10K", 10240L}, {"10kb", 10240L},
            {"2m", 2097152L}, {"2MB", 2097152L}, {"1g", 1073741824L}, {"4GB", 4294967296L}, {" 3 k ", 3072L},
            {"1.5k", 1536L}, {"", null}, {null, null}};
        for (Object[] item : cases) {
            Long volume;
            try {
                volume = PrimitiveValidation.getVolume((String) item[0]);
            } catch (Exception error) {
                t.check(false, "getVolume(" + item[0] + ") | " + error);
                continue;
            }
            t.equal(volume, item[1], "getVolume(\"" + item[0] + "\")");
        }
        t.rejects(IllegalArgumentException.class, () -> PrimitiveValidation.getVolume("ten megabytes"),
                "getVolume rejects text that is not a size");
    }

    private static void custom(TestKit t, Database db, Team team) throws Exception {
        Order order = order(db, team.getId());
        order.note = "bad";
        JsonObject errors = order.validate();
        t.check(Spy.model == order && Spy.field != null && "note".equals(Spy.field.getName())
                && Spy.column != null && "note".equals(Spy.column.value()),
                "a custom rule sees the model, field and column through the validator");
        t.check(hasCode(errors, "note", Invalid.CODE_INVALID_VALUE), "a custom rule can add an Invalid object");
        JsonArray noteErrors = errors.getAsJsonArray("note");
        t.equal(noteErrors.get(0).getAsJsonObject().get("message").getAsString(), "bad value", "custom message is kept");

        Validator validator = new Validator(order);
        validator.addInvalid(Invalid.CODE_REQUIRED, "x");
        t.check(!validator.validate() || validator.getInvalids().size() > 0, "validator collects invalids");
        validator.setInvalids(new ArrayList<>());
        t.equal(validator.getInvalids().size(), 0, "setInvalids replaces the list");
        Order other = new Order();
        validator.setModel(other);
        t.check(validator.getModel() == other, "setModel/getModel");
    }

    private static void invalidObject(TestKit t) {
        Invalid invalid = new Invalid(Invalid.CODE_MIN_VALUE, "Min value 1", new JsonPrimitive(1));
        t.equal(invalid.getCode(), Invalid.CODE_MIN_VALUE, "Invalid.getCode");
        t.equal(invalid.getMessage(), "Min value 1", "Invalid.getMessage");
        t.equal(invalid.getMeta(), new JsonPrimitive(1), "Invalid.getMeta");
        invalid.setCode(Invalid.CODE_MAX_VALUE);
        invalid.setMessage("Max value 9");
        invalid.setMeta(new JsonPrimitive(9));
        JsonObject json = invalid.toJson();
        t.check(json.get("code").getAsInt() == Invalid.CODE_MAX_VALUE && "Max value 9".equals(json.get("message").getAsString()),
                "Invalid setters change toJson()");
        t.check(Invalid.NOTNULL.getCode() == Invalid.CODE_REQUIRED && Invalid.UNIQUE.getCode() == Invalid.CODE_UNIQUE
                && Invalid.FOREIGN_KEY.getCode() == Invalid.CODE_FOREIGN_KEY, "shared Invalid constants keep their codes");
    }
}
