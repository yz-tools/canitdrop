/**
 * One problem found by a check, written in plain words.
 * The command is the one line of SQL that belongs to the fix. It is empty if there is none.
 */
public record Finding(String level, String account, String problem, String why, String fix, String command) {

    // Advice that more than one check gives. It is here, so the report always says it in the same words.
    static final String HOW_TO_FIND_OUT = "Look for the account's name in its settings, or ask the person who made it.";
    static final String EXAMPLE_PASSWORD = "your-new-password";
    static final String SHOWS_ACCESS = "This shows them exactly what the account may do, and changes nothing:";
}
