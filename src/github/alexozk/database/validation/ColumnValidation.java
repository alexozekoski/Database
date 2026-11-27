package github.alexozk.database.validation;

import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import github.alexozk.database.model.ModelUtil;
import github.alexozk.database.model.Serial;
import github.alexozk.database.query.Query;
import static github.alexozk.database.validation.Invalid.FOREIGN_KEY;
import static github.alexozk.database.validation.Invalid.MAX_STRING;
import static github.alexozk.database.validation.Invalid.NOTNULL;
import static github.alexozk.database.validation.Invalid.UNIQUE;
import java.lang.reflect.Field;
import java.util.Objects;

/**
 * Checks the constraints of {@link github.alexozk.database.model.Column}: {@code notnull}, {@code varchar},
 * {@code unique} (queries the database, ignoring the row itself) and required foreign keys.
 *
 * @author alexo
 */
public class ColumnValidation implements Validation {

    /**
     * Creates the validation; models run it from {@code validate()}.
     */
    public ColumnValidation() {
    }

    @Override
    public void valid(Model model, Field field, Column column, Object value, Validator validator) {
        if (column.notnull() && value == null && !column.serial()) {
            validator.addInvalid(NOTNULL);
        }
        if (column.varchar() > 0 && value instanceof String && ((String) value).length() > column.varchar()) {
            validator.addInvalid(MAX_STRING);
        }
        if (column.unique()) {
            Object objectQuery = ModelUtil.getQuery(model, field, false);
            Query query = model.query().where(column.value(), objectQuery);
            if (model instanceof Serial) {
                Long id = ((Serial) model).getId();
                if (id != null) {
                    query.where("id", "!=", id);
                }
            }
            if (query.count() > 0) {
                validator.addInvalid(UNIQUE);
            }
        }

        if (ModelUtil.isForeign(column) && column.notnull()) {
            String table = ModelUtil.getForeignTable(column);
            Object objectQuery = ModelUtil.getQuery(model, field, false);
            String col = column.key().isEmpty() ? "id" : column.key();
            Query query = model.getDatabase().query().table(table).where(col, objectQuery);
            if (model instanceof Serial) {
                Long id = ((Serial) model).getId();
                if (id != null && !Objects.equals(objectQuery, id)) {
                    query.where("id", "!=", id);
                }
            }
            if (query.count() == 0) {
                validator.addInvalid(FOREIGN_KEY);
            }
        }
    }
}
