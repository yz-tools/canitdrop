import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Understands one line of an account's own list of rights (the command SHOW GRANTS). For example:
 * GRANT SELECT, UPDATE (`email`) ON `shop`.`customers` TO `my_ai`@`localhost`
 */
public class GrantLine {

    // A name between quotes is one piece, even if it holds a space or the word ON. A quote inside it is written twice.
    private static final Pattern PIECE = Pattern.compile(
            "`(?:[^`]|``)*`|'(?:[^'\\\\]|''|\\\\.)*'|\"(?:[^\"]|\"\")*\"|[(),.@*]|[^\\s`'\"(),.@*]+");

    // The list writes "ALL PRIVILEGES" when an account has every right. These are the ones that matter to this tool.
    private static final Set<String> ALL_RIGHTS = Set.of(
            "SELECT", "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "EXECUTE",
            "SUPER", "CREATE USER", "FILE", "PROCESS", "SHUTDOWN");

    /** Adds what this line says to everything the tool knows about the AI. */
    static void addTo(AiAccess access, String line) {
        // The tool tries every role itself, so it does not matter which one is on from the start.
        // REVOKE takes a right away. Without it the answer can be too strict, but never too kind.
        if (line.startsWith("SET DEFAULT ROLE") || line.startsWith("REVOKE")) {
            return;
        }
        List<String> pieces = new ArrayList<>();
        Matcher matcher = PIECE.matcher(line);
        while (matcher.find()) {
            pieces.add(matcher.group());
        }
        int on = pieces.indexOf("ON");
        int to = pieces.indexOf("TO");
        if (line.startsWith("GRANT ") && on < 0 && to > 1) {
            addRoles(access, pieces, to);
        } else if (line.startsWith("GRANT ") && on > 1 && to >= on + 4) {
            addRights(access, pieces, on, to);
        } else {
            // Do not show the line itself, because it can hold a scrambled password.
            access.unclear.add("a line in its list of rights that this tool does not understand");
        }
    }

    /** For example: GRANT `writer` TO `my_ai`@`localhost` */
    private static void addRoles(AiAccess access, List<String> pieces, int to) {
        // Without @ this is a role inside another role. It switches on together with the other one.
        if (pieces.size() <= to + 2 || !pieces.get(to + 2).equals("@")) {
            return;
        }
        for (List<String> role : splitAtCommas(pieces.subList(1, to))) {
            String name = String.join("", role);
            access.roles.add(name);
            if (pieces.subList(to, pieces.size()).contains("ADMIN")) {
                access.unclear.add("who else gets the role " + name + ", because it may give this role to others");
            }
        }
    }

    /** For example: GRANT SELECT, UPDATE (`email`) ON `shop`.`customers` TO `my_ai`@`localhost` */
    private static void addRights(AiAccess access, List<String> pieces, int on, int to) {
        boolean mayShare = Collections.indexOfSubList(
                pieces.subList(to, pieces.size()), List.of("GRANT", "OPTION")) >= 0;
        for (List<String> part : splitAtCommas(pieces.subList(1, on))) {
            // A right can be for a few columns only. Their names follow between brackets.
            int bracket = part.indexOf("(");
            String right = String.join(" ", bracket < 0 ? part : part.subList(0, bracket));
            List<String> columns = new ArrayList<>();
            if (bracket >= 0) {
                splitAtCommas(part.subList(bracket + 1, part.size() - 1))
                        .forEach(column -> columns.add(unquote(column.get(0))));
            }
            Set<String> rights = new TreeSet<>(right.equals("ALL PRIVILEGES") ? ALL_RIGHTS : Set.of(right));
            if (mayShare) {
                rights.add("GRANT OPTION");
            }
            addTo(access, pieces.subList(on + 1, to), columns, rights);
        }
    }

    /** The target is the part after ON: the whole server, a database, a table, a program or another account. */
    private static void addTo(AiAccess access, List<String> target, List<String> columns, Set<String> rights) {
        if (target.equals(List.of("*", ".", "*"))) {
            access.serverRights.addAll(rights);
        } else if (target.get(1).equals("@")) {
            access.unclear.add("what the account " + String.join("", target)
                    + " may do, because it can act as that account");
        } else if (target.size() > 3) {
            // For example: PROCEDURE `shop`.`wipe`
            List<String> name = target.subList(target.size() - 3, target.size());
            access.programs.add(programName(unquote(name.get(0)), unquote(name.get(2))));
        } else {
            String database = unquote(target.get(0));
            String table = target.get(2).equals("*") ? null : unquote(target.get(2));
            if (columns.isEmpty()) {
                access.add(new Place(database, table, null, true), rights);
            }
            for (String column : columns) {
                access.add(new Place(database, table, column, true), rights);
            }
        }
    }

    static String programName(String database, String program) {
        return database + "." + program;
    }

    /** Splits a list at its commas, but not at the commas between brackets. */
    private static List<List<String>> splitAtCommas(List<String> pieces) {
        List<List<String>> parts = new ArrayList<>();
        parts.add(new ArrayList<>());
        boolean inBrackets = false;
        for (String piece : pieces) {
            if (piece.equals(",") && !inBrackets) {
                parts.add(new ArrayList<>());
                continue;
            }
            if (piece.equals("(") || piece.equals(")")) {
                inBrackets = piece.equals("(");
            }
            parts.get(parts.size() - 1).add(piece);
        }
        return parts;
    }

    private static String unquote(String piece) {
        String quote = piece.substring(0, 1);
        if (!"`'\"".contains(quote)) {
            return piece;
        }
        return piece.substring(1, piece.length() - 1).replace(quote + quote, quote);
    }
}
