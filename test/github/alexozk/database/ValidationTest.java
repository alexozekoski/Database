package github.alexozk.database;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import github.alexozk.database.migration.Migration;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.ModelSerial;
import github.alexozk.database.model.Table;
import github.alexozk.database.validation.Invalid;
import github.alexozk.database.validation.PrimitiveValidation;
import github.alexozk.database.validation.Validation;
import github.alexozk.database.validation.Validator;
import github.alexozk.database.validation.primitive.ValidationBoolean;
import github.alexozk.database.validation.primitive.ValidationCharacter;
import github.alexozk.database.validation.primitive.ValidationCustom;
import github.alexozk.database.validation.primitive.ValidationDouble;
import github.alexozk.database.validation.primitive.ValidationInteger;
import github.alexozk.database.validation.primitive.ValidationLong;
import github.alexozk.database.validation.primitive.ValidationString;
import java.lang.reflect.Field;

/** Annotation-driven validation, custom rules, unique checks against the database and error JSON. */
public final class ValidationTest {

    public static class EvenLength implements Validation<Account, Object> {

        @Override
        public void valid(Account model, Field field, Column column, Object value, Validator validator) {
            if (value instanceof String && ((String) value).length() % 2 != 0) {
                validator.addInvalid(Invalid.CODE_INVALID_VALUE, "Length must be even");
            }
        }
    }

    @Table("validated_accounts")
    public static class Account extends ModelSerial<Account> {

        @Column(value = "email", notnull = true, unique = true)
        @ValidationString(regexp = "^[^@\\s]+@[^@\\s]+\\.[a-z]+$")
        public String email;

        @Column(value = "username", varchar = 8)
        @ValidationString(min = 3, max = 8)
        public String username;

        @Column("role")
        @ValidationString(value = {"admin", "user"})
        public String role;

        @Column("age")
        @ValidationInteger(min = 18, max = 120)
        public Integer age;

        @Column("level")
        @ValidationInteger(value = {1, 2, 3})
        public Integer level;

        @Column("quota")
        @ValidationLong(min = 0, maxVolume = "10m")
        public Long quota;

        @Column("rating")
        @ValidationDouble(min = 0.5, max = 5)
        public Double rating;

        @Column("accepted")
        @ValidationBoolean(true)
        public Boolean accepted;

        @Column("grade")
        @ValidationCharacter(min = 'A', max = 'F')
        public Character grade;

        @Column("code")
        @ValidationCustom(EvenLength.class)
        public String code;

        @Column(value = "tags")
        @ValidationString(max = 4)
        public String[] tags;

        @Column(value = "notes", notnull = true, validate = false)
        public String notes;

        @Override
        public void onValidateColumn(Column column, Object value, Validator validator) {
            if ("username".equals(column.value()) && "root".equals(value)) {
                validator.addInvalid(99, "Reserved username", new JsonPrimitive("root"));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        TestKit t = new TestKit("ValidationTest");
        SQLite db = TestKit.memory();
        try {
            Migration.migrate(db, Account.class);
            valid(t, db);
            invalid(t, db);
            unique(t, db);
            helpers(t, db);
        } finally {
            db.tryDisconnect();
        }
        t.done();
    }

    private static Account validAccount(Database db) {
        Account account = new Account();
        account.setDatabase(db);
        account.email = "ana@example.com";
        account.username = "ana";
        account.role = "admin";
        account.age = 30;
        account.level = 2;
        account.quota = 1024L;
        account.rating = 4.5;
        account.accepted = true;
        account.grade = 'B';
        account.code = "ab";
        account.tags = new String[]{"java", "sql"};
        account.notes = "internal";
        return account;
    }

    private static void valid(TestKit t, SQLite db) {
        Account account = validAccount(db);
        t.equal(account.validate(), null, "validate() returns null when every rule passes");
        account.notes = null;
        t.equal(account.validate(), null, "validate=false skips notnull on that column");
    }

    private static boolean hasCode(JsonObject errors, String column, int code) {
        if (errors == null || !errors.has(column)) {
            return false;
        }
        for (com.google.gson.JsonElement item : errors.getAsJsonArray(column)) {
            if (item.getAsJsonObject().get("code").getAsInt() == code) {
                return true;
            }
        }
        return false;
    }

    private static void invalid(TestKit t, SQLite db) {
        Account account = validAccount(db);
        account.email = null;
        account.username = "toolongname";
        account.role = "guest";
        account.age = 12;
        account.level = 9;
        account.quota = 11L * 1024 * 1024;
        account.rating = 9.0;
        account.accepted = false;
        account.grade = 'Z';
        account.code = "abc";
        account.tags = new String[]{"ok", "too-long"};
        JsonObject errors = account.validate();
        t.check(errors != null, "validate() returns an error object");
        t.check(hasCode(errors, "email", Invalid.CODE_REQUIRED), "notnull -> CODE_REQUIRED");
        t.check(hasCode(errors, "username", Invalid.CODE_MAX_STRING), "varchar(8) -> CODE_MAX_STRING");
        t.check(hasCode(errors, "username", Invalid.CODE_MAX_LENGTH), "@ValidationString(max) -> CODE_MAX_LENGTH");
        t.check(errors.getAsJsonArray("username").get(1).getAsJsonObject().get("meta").getAsInt() == 8,
                "Length errors include the limit as meta");
        t.check(errors.has("role"), "@ValidationString(value) rejects values outside the list");
        t.check(hasCode(errors, "age", Invalid.CODE_MIN_VALUE), "@ValidationInteger(min) -> CODE_MIN_VALUE");
        t.check(errors.has("level"), "@ValidationInteger(value) rejects values outside the list");
        t.check(hasCode(errors, "quota", Invalid.CODE_MAX_VALUE), "@ValidationLong(maxVolume=10m) rejects 11 MiB");
        t.check(hasCode(errors, "rating", Invalid.CODE_MAX_VALUE), "@ValidationDouble(max) -> CODE_MAX_VALUE");
        t.check(hasCode(errors, "accepted", Invalid.CODE_INVALID_VALUE), "@ValidationBoolean(true) rejects false");
        t.check(hasCode(errors, "grade", Invalid.CODE_MAX_VALUE), "@ValidationCharacter(max) -> CODE_MAX_VALUE");
        t.check(hasCode(errors, "code", Invalid.CODE_INVALID_VALUE), "@ValidationCustom runs the custom Validation class");
        t.check(hasCode(errors, "tags", Invalid.CODE_MAX_LENGTH), "Array values are validated element by element");
        t.check(!errors.has("notes"), "validate=false columns never appear in errors");
        t.equal(errors.keySet().size(), 11, "Exactly the invalid columns are reported");

        account.email = "not-an-email";
        t.check(hasCode(account.validate("email"), "email", Invalid.CODE_INVALID_VALUE), "@ValidationString(regexp)");
        JsonObject onlyAge = account.validate("age");
        t.check(onlyAge != null && onlyAge.keySet().size() == 1 && onlyAge.has("age"), "validate(columns) limits the checked columns");
        account.username = "root";
        JsonObject custom = account.validate("username");
        t.check(hasCode(custom, "username", 99), "onValidateColumn adds custom errors");
        JsonArray rootErrors = custom.getAsJsonArray("username");
        t.equal(rootErrors.get(0).getAsJsonObject().get("message").getAsString(), "Reserved username", "Custom error message");
        t.check(account.validateToString().contains("\"username\""), "validateToString pretty-prints the errors");
    }

    private static void unique(TestKit t, SQLite db) throws Exception {
        Account first = validAccount(db);
        first.tryInsert();
        t.equal(first.validate(), null, "unique ignores the row's own id (Serial)");
        Account duplicate = validAccount(db);
        t.check(hasCode(duplicate.validate("email"), "email", Invalid.CODE_UNIQUE), "unique=true detects an existing value");
        duplicate.email = "other@example.com";
        t.equal(duplicate.validate("email"), null, "unique passes for a new value");
    }

    private static void helpers(TestKit t, SQLite db) {
        t.equal(PrimitiveValidation.getVolume("2k"), 2048L, "getVolume(k)");
        t.equal(PrimitiveValidation.getVolume("10M"), 10L * 1024 * 1024, "getVolume(M) is case-insensitive");
        t.equal(PrimitiveValidation.getVolume("1g"), 1024L * 1024 * 1024, "getVolume(g)");
        t.equal(PrimitiveValidation.getVolume("512b"), 512L, "getVolume(b)");
        t.equal(PrimitiveValidation.getVolume("   "), null, "getVolume(blank) is null");
        Invalid invalid = new Invalid(7, "Message", new JsonPrimitive(1));
        t.equal(invalid.toJson().toString(), "{\"message\":\"Message\",\"meta\":1,\"code\":7}", "Invalid.toJson");

        Validation<Account, Object> global = (model, field, column, value, validator) -> {
            if ("role".equals(column.value()) && "admin".equals(value)) {
                validator.addInvalid(50, "Admins are frozen");
            }
        };
        Validator.VALIDATIONS.add(global);
        try {
            t.check(hasCode(validAccount(db).validate("role"), "role", 50), "Validator.VALIDATIONS accepts global rules");
        } finally {
            Validator.VALIDATIONS.remove(global);
        }
        t.equal(validAccount(db).validate("role"), null, "Removing a global rule restores the default behaviour");
    }
}
