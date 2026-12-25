import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The rules for check 2: how risky is the access that one account has? */
public class AccessRules {

    /** What one account may do: rights on the whole server, and rights on each database. Its roles count too. */
    public record Access(Set<String> serverRights, boolean canShareRights, Map<String, Set<String>> databaseRights,
                         List<String> roles) {
    }

    /** What an account can do, in plain words, sorted by how serious it is. */
    public record Risks(List<String> dangers, List<String> warnings) {
    }

    // Any of these is enough to change or damage the tables they cover.
    private static final Set<String> CHANGE_RIGHTS = Set.of("INSERT", "UPDATE", "DELETE", "DROP", "ALTER");

    // MySQL 8 split the right SUPER into many smaller ones. This one is enough to change the settings...
    private static final Set<String> SETTINGS_RIGHTS = Set.of("SUPER", "SYSTEM_VARIABLES_ADMIN");

    // ...and with one of these, an account can take a role, or make a program that runs as someone else.
    // The last two are the names for that in MySQL 8.0 and in newer versions of MariaDB.
    private static final Set<String> BORROW_RIGHTS = Set.of(
            "ROLE_ADMIN", "SET_ANY_DEFINER", "SET_USER_ID", "SET USER");

    // MariaDB can give rights to everyone at once. The report shows that as if it is an account with this name.
    static final String EVERYONE = "'PUBLIC'@''";

    /** The risks of rights on the whole server. Check 2 and the AI check both use this. */
    static Risks findServerRisks(Set<String> server, boolean canShareRights) {
        List<String> dangers = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (hasAny(server, SETTINGS_RIGHTS)) {
            dangers.add("change important server settings");
        }
        if (server.contains("CREATE USER")) {
            dangers.add("create, change and remove accounts");
        } else if (hasAny(server, BORROW_RIGHTS)) {
            dangers.add("use the rights of other accounts");
        }
        if (server.contains("FILE")) {
            dangers.add("read and write files on the database computer");
        }
        if (canShareRights) {
            dangers.add("give its own access to other accounts");
        }
        if (hasAny(server, CHANGE_RIGHTS)) {
            dangers.add("change data in every database, including the one that stores the accounts");
        }
        if (server.contains("SELECT")) {
            warnings.add("read the data in every database");
        }
        if (server.contains("PROCESS")) {
            warnings.add("see what other accounts are doing");
        }
        if (server.contains("SHUTDOWN")) {
            warnings.add("switch off the database");
        }
        return new Risks(dangers, warnings);
    }

    /** Returns the problem to report, or null if nothing risky was found. */
    static Finding judge(String account, Access access) {
        Risks risks = findServerRisks(access.serverRights(), access.canShareRights());
        List<String> dangers = risks.dangers();
        List<String> warnings = risks.warnings();

        // Rights on the built-in "mysql" database, where the accounts are stored.
        for (Map.Entry<String, Set<String>> entry : access.databaseRights().entrySet()) {
            if (!covers(entry.getKey(), "mysql")) {
                continue;
            }
            if (hasAny(entry.getValue(), CHANGE_RIGHTS)) {
                dangers.add("change the built-in mysql database, where accounts are stored");
            } else if (entry.getValue().contains("SELECT")) {
                warnings.add("read the built-in mysql database, where scrambled passwords are stored");
            }
        }

        if (dangers.isEmpty() && warnings.isEmpty()) {
            return null;
        }
        String level = dangers.isEmpty() ? "WARNING" : "DANGER";
        List<String> all = new ArrayList<>(dangers);
        all.addAll(warnings);
        if (account.equals(EVERYONE)) {
            return new Finding(level, account,
                    "This is not an account. It means everyone. So every account can do this, also a new one:\n- "
                            + String.join("\n- ", all),
                    "If someone steals any login, even that of a small app, they can do this too.",
                    "Ask someone who knows databases if everyone really needs this, and to remove it if not.\n"
                            + "This shows them exactly what everyone may do, and changes nothing:",
                    "SHOW GRANTS FOR PUBLIC;");
        }
        String command = "SHOW GRANTS FOR " + account + ";";
        for (String role : access.roles()) {
            command += " SHOW GRANTS FOR " + role + ";";
        }
        String why = dangers.isEmpty()
                ? "If someone steals this login, they can do this too."
                : "A stolen login could take over or damage the whole server.";
        return new Finding(level, account,
                "This account can:\n- " + String.join("\n- ", all),
                why,
                "Find out which website or app uses this account, and if it really needs this.\n"
                        + Finding.HOW_TO_FIND_OUT + "\n"
                        + "If it does not need this, ask someone who knows databases to remove that access.\n"
                        + Finding.SHOWS_ACCESS,
                command);
    }

    /**
     * Does a permission for "name" also count for this database?
     * The name in a permission can hold wildcards: % means any text and _ means any one letter.
     */
    static boolean covers(String name, String database) {
        StringBuilder pattern = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char letter = name.charAt(i);
            if (letter == '\\' && i + 1 < name.length()) {
                i++;
                pattern.append(java.util.regex.Pattern.quote(String.valueOf(name.charAt(i))));
            } else if (letter == '%') {
                pattern.append(".*");
            } else if (letter == '_') {
                pattern.append('.');
            } else {
                pattern.append(java.util.regex.Pattern.quote(String.valueOf(letter)));
            }
        }
        return database.matches("(?i)" + pattern);
    }

    private static boolean hasAny(Set<String> rights, Set<String> wanted) {
        return rights.stream().anyMatch(wanted::contains);
    }
}
