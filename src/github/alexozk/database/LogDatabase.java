package github.alexozk.database;

/**
 * Global switch for the errors swallowed by the non-throwing ({@code xxx} instead of {@code tryXxx}) methods.
 * Disabled by default.
 *
 * @author alexo
 */
public class LogDatabase {

    /**
     * Not meant to be created: every method is static.
     */
    public LogDatabase() {
    }

    /** When {@code true}, swallowed errors and warnings are printed with their stack trace. */
    public static boolean show = false;
    
    /** Starts printing swallowed errors. */
    public static void enable(){
        show = true;
    }
    
    /** Stops printing swallowed errors. */
    public static void disable(){
        show = false;
    }

    /**
     * Prints an error when logging is enabled.
     *
     * @param e the error
     */
    public static void printError(Exception e) {
        if (show) {
            e.printStackTrace();
        }
    }

    /**
     * Prints a warning on the standard error stream, whether logging is enabled or not: it is meant for problems in
     * data the developer supplies, such as seed files, that would otherwise go unnoticed.
     *
     * @param message the warning
     */
    public static void warn(String message) {
        System.err.println("[UniversalJDBC] WARNING: " + message);
    }

    /**
     * Prints a warning when logging is enabled.
     *
     * @param e the warning
     */
    public static void printWarning(Exception e) {
        if (show) {
            e.printStackTrace();
        }
    }
}
