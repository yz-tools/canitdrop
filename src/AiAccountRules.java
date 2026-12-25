import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** The rules for the AI check: what is the worst your AI could do with its login? */
public class AiAccountRules {

    /** The answer in one line, and the details behind it. The command is empty if there is none. */
    public record Answer(String level, String inOneLine, AiAccess access, List<String> can,
                         List<String> unclear, String why, String fix, String command) {
    }

    // The rights this tool can judge. The last line holds rights that cannot harm your data.
    private static final Set<String> KNOWN_RIGHTS = Set.of(
            "SELECT", "INSERT", "UPDATE", "DELETE", "DROP", "ALTER",
            "SUPER", "CREATE USER", "FILE", "PROCESS", "SHUTDOWN",
            "USAGE", "SHOW DATABASES", "SHOW VIEW", "SHOW CREATE ROUTINE", "SHOW_ROUTINE", "CREATE TEMPORARY TABLES");

    /** Always gives an answer, because "no problems found" would promise too much. */
    static Answer judge(AiAccess access) {
        // Rights on the whole server follow the same rules as check 2.
        AccessRules.Risks server = AccessRules.findServerRisks(
                access.serverRights, access.serverRights.contains("GRANT OPTION"));
        boolean isAdmin = !server.dangers().isEmpty();

        // Sort the places by how serious it is what the AI can do there.
        Map<Place, String> dangers = new LinkedHashMap<>();
        Map<Place, String> warnings = new LinkedHashMap<>();
        Map<Place, String> smaller = new LinkedHashMap<>();
        access.places.forEach((place, rights) -> {
            String actions = describe(rights);
            if (actions.isEmpty() || access.serverRights.containsAll(rights)) {
                return; // nothing about data, or already said for the whole server
            }
            if (isDanger(place, rights)) {
                dangers.put(place, actions);
            } else if (rights.contains("INSERT") || place.isWholeDatabase() || place.holdsAccounts()) {
                warnings.put(place, actions);
            } else {
                smaller.put(place, actions);
            }
        });
        List<String> can = new ArrayList<>(server.dangers());
        can.addAll(inWords(dangers));
        can.addAll(server.warnings());
        can.addAll(inWords(warnings));
        can.addAll(inWords(smaller));

        // An admin can do everything, so nothing else matters then.
        List<String> unclear = isAdmin ? new ArrayList<>() : findUnclear(access);
        if (!access.typedUser.equals(access.user)) {
            unclear.add("if your AI really uses this account. You typed " + access.typedUser
                    + ", but the database used " + (access.user.isEmpty() ? "an account without a name" : access.user));
        }

        String level;
        String why;
        String fix;
        if (access.user.equals("root") || isAdmin || !dangers.isEmpty()) {
            level = "DANGER";
            why = "An AI can make mistakes or be tricked. Your data could be changed or lost.";
            fix = "Give your AI its own account that can only read the tables it needs.\n"
                    + "If it must change data, allow that on a few tables only, and keep a backup.\n"
                    + "Then run this tool again with the new account.\n";
        } else if (!unclear.isEmpty()) {
            level = "CHECK BY HAND";
            why = "The unclear part may let your AI change or delete data.";
            fix = "Ask someone who knows databases what the unclear part allows.\n";
        } else if (!warnings.isEmpty() || !server.warnings().isEmpty()) {
            level = "WARNING";
            why = "An AI can make mistakes or be tricked. " + whatCouldGoWrong(access);
            fix = "Limit your AI to the tables it needs.\n";
        } else if (!smaller.isEmpty()) {
            return new Answer("INFO", inOneLine("INFO", access, false), access, can, unclear,
                    "The tool found no way for it to change data. But it could show what it reads to the wrong person.",
                    "Check that nothing private is stored there, such as customer details.", "");
        } else {
            return new Answer("INFO", inOneLine("INFO", access, false), access, can, unclear,
                    "This is fine. But maybe your AI uses a different login.",
                    "Look in your AI's settings to see which login it uses.", "");
        }

        if (!level.equals("CHECK BY HAND")) {
            fix += "Before you change this account, look for its name in the settings of your website and apps.\n"
                    + "Someone who knows databases can help.\n";
        }
        String command = "SHOW GRANTS FOR " + quote(access.user) + "@" + quote(access.host) + ";";
        if (!isAdmin) {
            for (String role : access.roles) {
                command += " SHOW GRANTS FOR " + role + ";";
            }
        }
        if (!access.openForEveryone.isEmpty()) {
            command += " SHOW GRANTS FOR PUBLIC;";
        }
        return new Answer(level, inOneLine(level, access, isAdmin), access, can, unclear, why,
                firstAdvice(access) + fix + whatTheCommandShows(access), command);
    }

    /** The answer in one sentence. It only names the most serious thing, because the details follow below it. */
    private static String inOneLine(String level, AiAccess access, boolean isAdmin) {
        switch (level) {
            case "DANGER" -> {
                if (access.user.equals("root")) {
                    return "Your AI uses root, the main admin account.";
                }
                // Whoever can change the place that holds the accounts can also become an admin.
                if (isAdmin || access.places.entrySet().stream().anyMatch(entry ->
                        entry.getKey().holdsAccounts() && isDanger(entry.getKey(), entry.getValue()))) {
                    return "Your AI has admin powers.";
                }
                boolean change = may(access, "UPDATE", "ALTER");
                boolean delete = may(access, "DELETE", "DROP", "ALTER");
                return "Your AI can " + (!delete ? "change" : change ? "change and delete" : "delete") + " data.";
            }
            case "CHECK BY HAND" -> {
                return "Your AI may be able to do more than this tool can see.";
            }
            case "WARNING" -> {
                if (may(access, "INSERT")) {
                    return "Your AI can add data.";
                }
                if (may(access, "SHUTDOWN")) {
                    return "Your AI can switch off the database.";
                }
                List<Place> readable = access.places.entrySet().stream()
                        .filter(entry -> entry.getValue().contains("SELECT")).map(Map.Entry::getKey).toList();
                if (access.serverRights.contains("SELECT")
                        || readable.stream().anyMatch(place -> place.database().equals("%"))) {
                    return "Your AI can read every database.";
                }
                if (readable.stream().anyMatch(Place::holdsAccounts)) {
                    return "Your AI can read the place where the accounts are stored.";
                }
                return readable.stream().anyMatch(Place::isWholeDatabase)
                        ? "Your AI can read a whole database." : "Your AI can see what other accounts are doing.";
            }
            default -> {
                long tables = access.places.entrySet().stream()
                        .filter(entry -> entry.getValue().contains("SELECT"))
                        .map(entry -> entry.getKey().wholeTable()).distinct().count();
                return tables == 0 ? "Your AI can log in, but the tool found no data it can use."
                        : canOnlyRead(tables);
            }
        }
    }

    /** This is what a safe account should get. */
    static String canOnlyRead(long tables) {
        return "Your AI can only read " + tables + (tables == 1 ? " table." : " tables.");
    }

    private static boolean may(AiAccess access, String... rights) {
        return Stream.of(rights).anyMatch(right -> access.serverRights.contains(right)
                || access.places.values().stream().anyMatch(some -> some.contains(right)));
    }

    /** One line for each place. Tables of the same database share a line if the AI can do the same with them. */
    private static List<String> inWords(Map<Place, String> actionsByPlace) {
        Map<List<String>, List<Place>> groups = new LinkedHashMap<>();
        actionsByPlace.forEach((place, actions) -> groups.computeIfAbsent(
                List.of(actions, place.surroundings()), key -> new ArrayList<>()).add(place));
        List<String> lines = new ArrayList<>();
        groups.forEach((key, places) -> lines.add(key.get(0) + " data in " + (places.size() == 1
                ? places.get(0).inWords()
                : places.size() + key.get(1) + ": " + places.stream().map(Place::name).sorted()
                        .collect(Collectors.joining(", ")))));
        return lines;
    }

    /** What to do first. A new account does not solve this, because it can get the same rights or the same mix-up. */
    private static String firstAdvice(AiAccess access) {
        String advice = "";
        if (!access.typedUser.equals(access.user)) {
            advice += "First check if you typed the name as it is in your AI's settings. Capital letters matter.\n";
        }
        List<String> open = new ArrayList<>();
        List<String> others = new ArrayList<>();
        Set<String> databases = unlistedDatabases(access);
        databases.addAll(access.openForEveryone);
        for (String database : databases) {
            if (database.matches("(?i)test(_.*)?")) {
                advice += "Often every account can use the database " + database + ", also a new one.\n"
                        + "So move real data out of it.\n";
            } else {
                (access.openForEveryone.contains(database) ? open : others).add(database);
            }
        }
        if (!open.isEmpty()) {
            advice += open.contains("*") ? "Some rights on the whole server are for every account, also a new one.\n"
                    : "Some rights on these databases are for every account, also a new one: "
                            + String.join(", ", open) + ".\n";
            advice += "MariaDB calls that PUBLIC. Ask someone who knows databases if everyone really needs that.\n";
        }
        if (!access.mandatoryRoles.isEmpty()) {
            advice += "Every account has these roles, also a new one: " + access.mandatoryRoles + "\n"
                    + "MySQL calls them mandatory. Ask someone who knows databases if everyone really needs them.\n";
        }
        if (!others.isEmpty()) {
            advice += "Some rights on these databases are not on the account's own list: "
                    + String.join(", ", others) + ".\n"
                    + "Find out where they come from, because a new account can have them too.\n";
        }
        return advice;
    }

    private static String whatTheCommandShows(AiAccess access) {
        return unlistedDatabases(access).isEmpty() ? Finding.SHOWS_ACCESS
                : "This shows them the account's own list, and changes nothing:";
    }

    /** The databases where the AI has rights that are not on the account's own list. */
    private static Set<String> unlistedDatabases(AiAccess access) {
        return access.places.keySet().stream().filter(place -> !place.listed()).map(Place::database)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** Can the AI change or delete data that is already there? */
    private static boolean isDanger(Place place, Set<String> rights) {
        // Whoever can add to the place that holds the accounts could make a new admin account.
        return rights.contains("UPDATE") || rights.contains("DELETE")
                || rights.contains("DROP") || rights.contains("ALTER")
                || (rights.contains("INSERT") && place.holdsAccounts());
    }

    /** What could happen with a WARNING? PROCESS shows what others are asking the database. */
    private static String whatCouldGoWrong(AiAccess access) {
        if (!may(access, "SELECT", "PROCESS")) {
            return "It could add wrong data or disturb your website or app.";
        }
        return may(access, "INSERT") ? "It could add wrong data, or show private data to the wrong person."
                : "It could show private data to the wrong person.";
    }

    /** Everything this tool does not follow or does not know. */
    private static List<String> findUnclear(AiAccess access) {
        List<String> unclear = new ArrayList<>(access.unclear);
        if (access.programs.size() == 1) {
            unclear.add("what the stored program " + access.programs.iterator().next() + " does");
        } else if (!access.programs.isEmpty()) {
            unclear.add("what " + access.programs.size() + " stored programs do: "
                    + String.join(", ", access.programs));
        }
        addUnknownRights(unclear, access.serverRights, "the whole server");

        // Where the AI can already change or delete data, other rights add little.
        Set<String> databases = new TreeSet<>();
        access.places.forEach((place, rights) -> {
            if (!isDanger(place, rights)) {
                addUnknownRights(unclear, rights, place.inWords());
                if (!place.listed()) {
                    databases.add(place.database());
                }
            }
        });
        databases.forEach(database -> unclear.add("what else it may do in the database " + database));
        return unclear;
    }

    private static void addUnknownRights(List<String> unclear, Set<String> rights, String place) {
        Set<String> unknown = new TreeSet<>(rights);
        unknown.removeAll(KNOWN_RIGHTS);
        if (!unknown.isEmpty()) {
            unclear.add("other rights on " + place + ": " + String.join(", ", unknown));
        }
    }

    /** For example: read, add and delete. It is empty if the rights are about something else. */
    private static String describe(Set<String> rights) {
        List<String> actions = new ArrayList<>();
        if (rights.contains("SELECT")) {
            actions.add("read");
        }
        if (rights.contains("INSERT")) {
            actions.add("add");
        }
        if (rights.contains("UPDATE") || rights.contains("ALTER")) {
            actions.add("change");
        }
        if (rights.contains("DELETE") || rights.contains("DROP") || rights.contains("ALTER")) {
            actions.add("delete");
        }
        String text = String.join(", ", actions);
        int lastComma = text.lastIndexOf(", ");
        return lastComma < 0 ? text : text.substring(0, lastComma) + " and " + text.substring(lastComma + 2);
    }

    private static String quote(String text) {
        return "'" + text.replace("\\", "\\\\").replace("'", "''") + "'";
    }
}
