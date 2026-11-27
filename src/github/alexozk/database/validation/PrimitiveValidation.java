package github.alexozk.database.validation;

import com.google.gson.JsonPrimitive;
import github.alexozk.database.model.Column;
import github.alexozk.database.model.Model;
import static github.alexozk.database.validation.Invalid.CODE_MAX_VALUE;
import static github.alexozk.database.validation.Invalid.CODE_MIN_VALUE;
import static github.alexozk.database.validation.Invalid.NOT_EXISTS;
import github.alexozk.database.validation.primitive.ValidationDouble;
import github.alexozk.database.validation.primitive.ValidationInteger;
import github.alexozk.database.validation.primitive.ValidationLong;
import java.lang.reflect.Field;
import github.alexozk.database.validation.primitive.ValidationCharacter;

/**
 * Applies the numeric and character validation annotations ({@code @ValidationInteger}, {@code @ValidationLong},
 * {@code @ValidationDouble}, {@code @ValidationCharacter}).
 *
 * @author alexo
 */
public class PrimitiveValidation implements Validation {

    /**
     * Creates the validation; models run it from {@code validate()}.
     */
    public PrimitiveValidation() {
    }

    @Override
    public void valid(Model model, Field field, Column column, Object value, Validator validator) {
        
        ValidationInteger vs = field.getAnnotation(ValidationInteger.class);
        if (vs != null && value instanceof Integer) {
            validInt(validator, vs, (int) value);
        }
        ValidationLong vl = field.getAnnotation(ValidationLong.class);
        if (vl != null && value instanceof Long) {
            validLong(validator, vl, (long) value);
        }

        ValidationDouble vd = field.getAnnotation(ValidationDouble.class);
        if (vd != null && value instanceof Double) {
            validDouble(validator, vd, (double) value);
        }

        ValidationCharacter vc = field.getAnnotation(ValidationCharacter.class);
        if (vc != null && value instanceof Character) {
            validCharacter(validator, vc, (char) value);
        }

    }

    /**
     * Checks a character against its annotation.
     *
     * @param validator collects the errors
     * @param vs the annotation
     * @param value the value
     */
    public void validCharacter(Validator validator, ValidationCharacter vs, char value) {
        if (value < vs.min()) {
            validator.addInvalid(CODE_MIN_VALUE, "Min value " + vs.min(), new JsonPrimitive(vs.min()));
        }

        if (value > vs.max()) {
            validator.addInvalid(CODE_MAX_VALUE, "Max value " + vs.max(), new JsonPrimitive(vs.max()));
        }

        if (vs.value().length > 0) {
            boolean ok = false;
            for (double v : vs.value()) {
                if (v == value) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                validator.addInvalid(NOT_EXISTS);
            }
        }
    }

    /**
     * Checks a double against its annotation.
     *
     * @param validator collects the errors
     * @param vs the annotation
     * @param value the value
     */
    public void validDouble(Validator validator, ValidationDouble vs, double value) {
        if (value < vs.min()) {
            validator.addInvalid(CODE_MIN_VALUE, "Min value " + vs.min(), new JsonPrimitive(vs.min()));
        }

        if (value > vs.max()) {
            validator.addInvalid(CODE_MAX_VALUE, "Max value " + vs.max(), new JsonPrimitive(vs.max()));
        }

        if (vs.value().length > 0) {
            boolean ok = false;
            for (double v : vs.value()) {
                if (v == value) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                validator.addInvalid(NOT_EXISTS);
            }
        }
    }
    
    /**
     * Parses a size with an optional unit: {@code k} (1024), {@code m} (1024^2) or {@code g} (1024^3), optionally
     * followed by {@code b}, case-insensitive: {@code "512"}, {@code "512b"}, {@code "10k"}, {@code "2MB"},
     * {@code "1.5g"}. Spaces are ignored.
     *
     * @param value the size
     * @return the size in bytes (rounded), or {@code null} for {@code null} or blank text
     * @throws IllegalArgumentException if the text is not a size
     */
    public static final Long getVolume(String value) {
        if (value == null) {
            return null;
        }
        String text = value.replace(" ", "").toLowerCase(java.util.Locale.ROOT);
        if (text.isEmpty()) {
            return null;
        }
        java.util.regex.Matcher matcher = VOLUME.matcher(text);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid size \"" + value + "\": use a number with b, k, kb, m, mb, g or gb");
        }
        long mult = 1;
        if (matcher.group(2) != null) {
            switch (matcher.group(2)) {
                case "k":
                    mult = 1024L;
                    break;
                case "m":
                    mult = 1024L * 1024;
                    break;
                default:
                    mult = 1024L * 1024 * 1024;
            }
        }
        return new java.math.BigDecimal(matcher.group(1)).multiply(java.math.BigDecimal.valueOf(mult))
                .setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();
    }

    /** A size: a number, then optionally k, m or g, then optionally b ({@code 512}, {@code 10k}, {@code 2MB}). */
    private static final java.util.regex.Pattern VOLUME = java.util.regex.Pattern.compile("(\\d+(?:\\.\\d+)?)([kmg])?b?");

    /**
     * Checks a long against its annotation (including {@code minVolume}/{@code maxVolume}).
     *
     * @param validator collects the errors
     * @param vs the annotation
     * @param value the value
     */
    public void validLong(Validator validator, ValidationLong vs, long value) {
        if (value < vs.min()) {
            validator.addInvalid(CODE_MIN_VALUE, "Min value " + vs.min(), new JsonPrimitive(vs.min()));
        }

        if (value > vs.max()) {
            validator.addInvalid(CODE_MAX_VALUE, "Max value " + vs.max(), new JsonPrimitive(vs.max()));
        }
        
        if(!vs.minVolume().isEmpty()){
            Long volume = getVolume(vs.minVolume());
            if(volume != null && value < volume){
                validator.addInvalid(CODE_MIN_VALUE, "Min value " + vs.minVolume(), new JsonPrimitive(vs.minVolume()));
            }
            
        }
        
        if(!vs.maxVolume().isEmpty()){
            Long volume = getVolume(vs.maxVolume());
            if(volume != null && value > volume){
                validator.addInvalid(CODE_MAX_VALUE, "Max value " + vs.maxVolume(), new JsonPrimitive(vs.maxVolume()));
            }
            
        }

        if (vs.value().length > 0) {
            boolean ok = false;
            for (long v : vs.value()) {
                if (v == value) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                validator.addInvalid(NOT_EXISTS);
            }
        }
    }

    /**
     * Checks an int against its annotation.
     *
     * @param validator collects the errors
     * @param vs the annotation
     * @param value the value
     */
    public void validInt(Validator validator, ValidationInteger vs, int value) {
        if (value < vs.min()) {
            validator.addInvalid(CODE_MIN_VALUE, "Min value " + vs.min(), new JsonPrimitive(vs.min()));
        }

        if (value > vs.max()) {
            validator.addInvalid(CODE_MAX_VALUE, "Max value " + vs.max(), new JsonPrimitive(vs.max()));
        }

        if (vs.value().length > 0) {
            boolean ok = false;
            for (int v : vs.value()) {
                if (v == value) {
                    ok = true;
                    break;
                }
            }
            if (!ok) {
                validator.addInvalid(NOT_EXISTS);
            }
        }
    }

}
