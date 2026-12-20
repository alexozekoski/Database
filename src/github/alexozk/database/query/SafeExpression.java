package github.alexozk.database.query;

import github.alexozk.database.dialect.Dialect;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Checks and re-renders the small expressions that {@link Query#select(String...)}, {@link Query#orderBy(String, String)}
 * and {@link Query#groupBy(Object)} accept besides plain column names, such as {@code count(*)},
 * {@code max(id) AS last} or {@code lower(name)}.
 *
 * <p>An expression is accepted only when it is made of:</p>
 * <ul>
 * <li>calls to the functions of {@link #FUNCTIONS} (aggregates and side-effect-free string, number and date
 * functions), with {@code *} or {@code DISTINCT} as their first argument where SQL allows it;</li>
 * <li>column names, optionally qualified ({@code users.name}) or quoted ({@code "order"}); they are always rendered
 * quoted, so a keyword such as {@code current_user} is read as a column, never as SQL;</li>
 * <li>numbers, single-quoted strings without backslashes, parentheses and the operators {@code + - * / %}.</li>
 * </ul>
 *
 * <p>Anything else (subqueries, {@code ;}, comments, other functions such as {@code pg_sleep} or
 * {@code query_to_xml}, {@code CASE}, {@code CAST}) is rejected with an {@link IllegalArgumentException}. Those
 * belong in the {@code Raw} methods ({@link Query#selectRaw(String...)}, {@link Query#orderByRaw(String)},
 * {@link Query#groupByRaw(String)}), which never receive user input.</p>
 *
 * @author alexo
 */
final class SafeExpression {

    /** Functions accepted in expressions, lower-cased. */
    static final Set<String> FUNCTIONS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            // aggregates
            "count", "sum", "avg", "min", "max", "total", "group_concat", "string_agg", "array_agg", "bool_and",
            "bool_or", "every", "stddev", "variance",
            // text
            "lower", "upper", "length", "char_length", "character_length", "octet_length", "trim", "ltrim", "rtrim",
            "substr", "substring", "replace", "concat", "concat_ws", "left", "right", "lpad", "rpad", "reverse",
            "instr", "initcap",
            // numbers
            "abs", "round", "ceil", "ceiling", "floor", "sign", "mod", "power", "sqrt", "trunc", "truncate",
            // NULL handling and comparison
            "coalesce", "nullif", "ifnull", "greatest", "least",
            // dates
            "date", "time", "datetime", "julianday", "strftime", "unixepoch", "date_trunc", "date_part", "to_char",
            "date_format", "year", "month", "day", "hour", "minute", "second", "now")));

    /** Deepest nesting of parentheses and calls, so a hostile expression cannot exhaust the stack. */
    private static final int MAX_DEPTH = 32;
    /** Arithmetic operators accepted between terms. */
    private static final String OPERATORS = "+-*/%";

    /** Kinds of token. */
    private enum Kind {
        /** A bare word: a column, a function or a keyword such as {@code DISTINCT}. */
        NAME,
        /** A name between double quotes or backticks. */
        QUOTED,
        /** A number. */
        NUMBER,
        /** A single-quoted string, without its quotes. */
        STRING,
        /** Punctuation or an operator. */
        SYMBOL,
        /** The end of the text. */
        END
    }

    /** One token of the expression. */
    private static final class Token {
        /** Kind of token. */
        final Kind kind;
        /** Text of the token (a string without its quotes). */
        final String text;
        /** Position in the expression, for error messages. */
        final int position;

        /**
         * Creates a token.
         *
         * @param kind the kind
         * @param text the text
         * @param position the position in the expression
         */
        Token(Kind kind, String text, int position) {
            this.kind = kind;
            this.text = text;
            this.position = position;
        }

        /**
         * Whether this is the given symbol.
         *
         * @param symbol the symbol, such as {@code (}
         * @return {@code true} for that symbol
         */
        boolean is(String symbol) {
            return kind == Kind.SYMBOL && text.equals(symbol);
        }

        /**
         * Whether this is the given bare word, in any case.
         *
         * @param word the word, such as {@code DISTINCT}
         * @return {@code true} for that word
         */
        boolean isWord(String word) {
            return kind == Kind.NAME && text.equalsIgnoreCase(word);
        }
    }

    /** The expression as given, for error messages. */
    private final String source;
    /** Dialect that quotes the names. */
    private final Dialect dialect;
    /** Tokens of the expression, ending with {@link Kind#END}. */
    private final List<Token> tokens;
    /** Position of the next token. */
    private int index;
    /** Current nesting, checked against {@link #MAX_DEPTH}. */
    private int depth;

    /**
     * Splits an expression into tokens.
     *
     * @param source the expression
     * @param dialect the dialect that quotes names
     * @throws IllegalArgumentException for a character outside the accepted subset
     */
    private SafeExpression(String source, Dialect dialect) {
        this.source = source;
        this.dialect = dialect;
        this.tokens = tokenize(source);
    }

    /**
     * Checks an expression and renders it with every column name quoted.
     *
     * @param expression the expression, for example {@code count(DISTINCT city)}
     * @param dialect the dialect used to quote names
     * @return the expression to put in the SQL text
     * @throws IllegalArgumentException when the expression contains anything outside the accepted subset
     */
    static String render(String expression, Dialect dialect) {
        if (expression == null || expression.trim().isEmpty()) {
            throw new IllegalArgumentException("Expression cannot be empty");
        }
        SafeExpression parser = new SafeExpression(expression, dialect);
        StringBuilder out = new StringBuilder();
        parser.expression(out);
        parser.expect(Kind.END, null);
        return checked(out.toString(), expression);
    }

    /**
     * Last line of defence: refuses a rendered text that contains, outside quoted text, a comment marker
     * ({@code --}, {@code /*}, {@code *}{@code /}, MySQL's {@code #}) or a statement separator ({@code ;}). The grammar
     * never produces them; this check makes sure a future change cannot either.
     *
     * @param rendered the rendered expression
     * @param source the expression as written, for the message
     * @return {@code rendered}
     * @throws IllegalArgumentException when such a sequence is found
     */
    static String checked(String rendered, String source) {
        char quote = 0;
        for (int i = 0; i < rendered.length(); i++) {
            char c = rendered.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    if (i + 1 < rendered.length() && rendered.charAt(i + 1) == quote) {
                        i++;
                    } else {
                        quote = 0;
                    }
                }
                continue;
            }
            if (c == '\'' || c == '"' || c == '`') {
                quote = c;
            } else if (c == ';' || c == '#' || i + 1 < rendered.length() && (c == '-' && rendered.charAt(i + 1) == '-'
                    || c == '/' && rendered.charAt(i + 1) == '*' || c == '*' && rendered.charAt(i + 1) == '/')) {
                throw new IllegalArgumentException("Unsafe SQL expression (it would render a comment or a statement"
                        + " separator at position " + i + "): " + source);
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("Unsafe SQL expression (unterminated quote in the rendered text): " + source);
        }
        return rendered;
    }

    /**
     * Checks a JSON join condition: one or more {@code table.column = table.column} comparisons joined by
     * {@code AND}, rendered with every name quoted. Values are refused, so the condition cannot be used to compare
     * the rows of another table with guessed values.
     *
     * @param condition the condition, for example {@code teams.id = people.team_id}
     * @param dialect the dialect used to quote names
     * @param resolver receives the parts of every name ({@code [teams, id]}) and returns the parts to render; it
     * throws {@link IllegalArgumentException} for names the caller does not accept
     * @return the condition to put after {@code ON}
     * @throws IllegalArgumentException for anything else
     */
    static String renderJoinCondition(String condition, Dialect dialect, UnaryOperator<List<String>> resolver) {
        if (condition == null || condition.trim().isEmpty()) {
            throw new IllegalArgumentException("Join condition cannot be empty");
        }
        SafeExpression parser = new SafeExpression(condition, dialect);
        StringBuilder out = new StringBuilder();
        while (true) {
            parser.joinName(out, resolver);
            parser.expect(Kind.SYMBOL, "=");
            out.append(" = ");
            parser.joinName(out, resolver);
            if (!parser.peek().isWord("AND")) {
                break;
            }
            parser.next();
            out.append(" AND ");
        }
        parser.expect(Kind.END, null);
        return checked(out.toString(), condition);
    }

    // ------------------------------------------------------------------ grammar

    /**
     * expression := term (operator term)*
     *
     * @param out receives the rendered SQL
     */
    private void expression(StringBuilder out) {
        if (++depth > MAX_DEPTH) {
            throw error(peek(), "expression nested too deeply");
        }
        term(out);
        while (peek().kind == Kind.SYMBOL && OPERATORS.contains(peek().text)) {
            out.append(' ').append(next().text).append(' ');
            term(out);
        }
        depth--;
    }

    /**
     * term := '-' term | number | string | '(' expression ')' | function '(' arguments ')' | path
     *
     * @param out receives the rendered SQL
     */
    private void term(StringBuilder out) {
        Token token = next();
        if (token.is("-")) {
            if (out.length() > 0 && out.charAt(out.length() - 1) == '-') {
                out.append(' '); // "- -1" must not become "--1", which starts a comment
            }
            out.append('-');
            term(out);
            return;
        }
        switch (token.kind) {
            case NUMBER:
                out.append(token.text);
                return;
            case STRING:
                out.append('\'').append(token.text.replace("'", "''")).append('\'');
                return;
            case NAME:
                if (peek().is("(")) {
                    call(out, token);
                    return;
                }
                path(out, token);
                return;
            case QUOTED:
                path(out, token);
                return;
            default:
                if (token.is("(")) {
                    out.append('(');
                    expression(out);
                    expect(Kind.SYMBOL, ")");
                    out.append(')');
                    return;
                }
                throw error(token, "unexpected " + describe(token));
        }
    }

    /**
     * function '(' ( '*' | [DISTINCT] expression (',' expression)* )? ')'
     *
     * @param out receives the rendered SQL
     * @param name the function name, followed by {@code (}
     */
    private void call(StringBuilder out, Token name) {
        if (!FUNCTIONS.contains(name.text.toLowerCase(Locale.ROOT))) {
            throw error(name, "function " + name.text + " is not allowed (use a Raw method)");
        }
        next(); // (
        out.append(name.text).append('(');
        if (peek().is(")")) {
            next();
            out.append(')');
            return;
        }
        if (peek().is("*")) {
            next();
            out.append('*');
            expect(Kind.SYMBOL, ")");
            out.append(')');
            return;
        }
        if (peek().isWord("DISTINCT")) {
            next();
            out.append("DISTINCT ");
        }
        expression(out);
        while (peek().is(",")) {
            next();
            out.append(", ");
            expression(out);
        }
        expect(Kind.SYMBOL, ")");
        out.append(')');
    }

    /**
     * path := name ('.' name)* ('.' '*')? with every name quoted
     *
     * @param out receives the rendered SQL
     * @param first the first name of the path
     */
    private void path(StringBuilder out, Token first) {
        if (first.kind != Kind.NAME && first.kind != Kind.QUOTED) {
            throw error(first, "expected a column name, found " + describe(first));
        }
        out.append(Dialect.quoteName(dialect, first.text));
        while (peek().is(".")) {
            next();
            Token part = next();
            if (part.is("*")) {
                out.append(".*");
                return;
            }
            if (part.kind != Kind.NAME && part.kind != Kind.QUOTED) {
                throw error(part, "expected a column name after '.', found " + describe(part));
            }
            out.append('.').append(Dialect.quoteName(dialect, part.text));
        }
    }

    /**
     * A dotted name of a join condition, resolved by the caller and rendered quoted.
     *
     * @param out receives the rendered SQL
     * @param resolver checks and maps the parts of the name
     */
    private void joinName(StringBuilder out, UnaryOperator<List<String>> resolver) {
        List<String> parts = new ArrayList<>();
        Token token = next();
        while (true) {
            if (token.kind != Kind.NAME && token.kind != Kind.QUOTED) {
                throw error(token, "expected a column name, found " + describe(token));
            }
            parts.add(token.text);
            if (!peek().is(".")) {
                break;
            }
            next();
            token = next();
        }
        List<String> resolved = resolver.apply(Collections.unmodifiableList(parts));
        for (int i = 0; i < resolved.size(); i++) {
            out.append(i == 0 ? "" : ".").append(Dialect.quoteName(dialect, resolved.get(i)));
        }
    }

    // ------------------------------------------------------------------ tokens

    /**
     * The next token, without consuming it.
     *
     * @return the token
     */
    private Token peek() {
        return tokens.get(index);
    }

    /**
     * Consumes the next token; {@link Kind#END} is never consumed.
     *
     * @return the token
     */
    private Token next() {
        Token token = tokens.get(index);
        if (token.kind != Kind.END) {
            index++;
        }
        return token;
    }

    /**
     * Consumes the next token, which must be of the given kind (and symbol).
     *
     * @param kind the kind expected
     * @param symbol the symbol expected, or {@code null} for any
     * @throws IllegalArgumentException when the token is different
     */
    private void expect(Kind kind, String symbol) {
        Token token = next();
        if (token.kind != kind || (symbol != null && !token.text.equals(symbol))) {
            throw error(token, "expected " + (kind == Kind.END ? "the end" : "'" + symbol + "'") + ", found "
                    + describe(token));
        }
    }

    /**
     * Builds the error for a rejected expression.
     *
     * @param token where the problem is
     * @param problem what is wrong
     * @return the exception to throw
     */
    private IllegalArgumentException error(Token token, String problem) {
        return new IllegalArgumentException("Unsafe SQL expression (" + problem + " at position " + token.position
                + "): " + source);
    }

    /**
     * Describes a token for an error message.
     *
     * @param token the token
     * @return {@code the end} or the quoted text
     */
    private static String describe(Token token) {
        return token.kind == Kind.END ? "the end" : "'" + token.text + "'";
    }

    /**
     * Splits an expression into tokens.
     *
     * @param text the expression
     * @return the tokens, ending with {@link Kind#END}
     * @throws IllegalArgumentException for a character outside the accepted subset, a comment, a malformed number, a backslash or an unterminated quote
     */
    private List<Token> tokenize(String text) {
        List<Token> list = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                i++;
            } else if (Character.isLetter(c) && c < 128 || c == '_') {
                int start = i;
                while (i < text.length() && (isAsciiLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) {
                    i++;
                }
                list.add(new Token(Kind.NAME, text.substring(start, i), start));
            } else if (c >= '0' && c <= '9') {
                int start = i;
                while (i < text.length() && Character.isDigit(text.charAt(i)) && text.charAt(i) < 128) {
                    i++;
                }
                if (i + 1 < text.length() && text.charAt(i) == '.' && text.charAt(i + 1) >= '0' && text.charAt(i + 1) <= '9') {
                    i++;
                    while (i < text.length() && text.charAt(i) >= '0' && text.charAt(i) <= '9') {
                        i++;
                    }
                }
                if (i < text.length() && (isAsciiLetterOrDigit(text.charAt(i)) || text.charAt(i) == '_')) {
                    throw new IllegalArgumentException("Unsafe SQL expression (malformed number at position " + start
                            + "): " + text);
                }
                list.add(new Token(Kind.NUMBER, text.substring(start, i), start));
            } else if (c == '\'' || c == '"' || c == '`') {
                int start = i;
                StringBuilder value = new StringBuilder();
                i++;
                boolean closed = false;
                while (i < text.length()) {
                    char d = text.charAt(i);
                    if (d == c) {
                        if (i + 1 < text.length() && text.charAt(i + 1) == c) {
                            value.append(c);
                            i += 2;
                            continue;
                        }
                        closed = true;
                        i++;
                        break;
                    }
                    if (d == '\\' || d == '\0') {
                        // a backslash escapes quotes in MySQL strings: refuse it instead of guessing the server mode
                        throw new IllegalArgumentException("Unsafe SQL expression (backslash or NUL in a quoted text at"
                                + " position " + i + "): " + text);
                    }
                    value.append(d);
                    i++;
                }
                if (!closed) {
                    throw new IllegalArgumentException("Unsafe SQL expression (unterminated quote at position " + start
                            + "): " + text);
                }
                if (c != '\'' && value.length() == 0) {
                    throw new IllegalArgumentException("Unsafe SQL expression (empty name at position " + start + "): "
                            + text);
                }
                list.add(new Token(c == '\'' ? Kind.STRING : Kind.QUOTED, value.toString(), start));
            } else if ("(),.=".indexOf(c) >= 0 || OPERATORS.indexOf(c) >= 0) {
                if (c == '-' && i + 1 < text.length() && text.charAt(i + 1) == '-'
                        || c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                    throw new IllegalArgumentException("Unsafe SQL expression (comment at position " + i + "): " + text);
                }
                list.add(new Token(Kind.SYMBOL, String.valueOf(c), i));
                i++;
            } else {
                throw new IllegalArgumentException("Unsafe SQL expression (character '" + (c == '\0' ? "\\0" : c)
                        + "' at position " + i + "): " + text);
            }
        }
        list.add(new Token(Kind.END, "", text.length()));
        return list;
    }

    /**
     * Whether a character is an ASCII letter or digit (other letters are refused in names).
     *
     * @param c the character
     * @return {@code true} for {@code A-Z}, {@code a-z} and {@code 0-9}
     */
    private static boolean isAsciiLetterOrDigit(char c) {
        return c < 128 && Character.isLetterOrDigit(c);
    }
}
