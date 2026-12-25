import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Prints the answer about the AI, and the findings of the other checks. */
public class Report {

    private static final String INDENT = " ".repeat(11);
    private static final int MAX_WIDTH = 95;

    /** Prints what the AI can do. The first line is the whole answer. Returns 1 if it is a problem, and else 0. */
    static int printAnswer(AiAccountRules.Answer answer) {
        printTitle("What your AI can do with this login");
        System.out.println("[" + answer.level() + "] " + answer.inOneLine());
        System.out.println();
        printPart("Account:", showName(answer.access().user));
        printPart("Login:", showPlaces(List.of(answer.access().host)));
        printList("It can:", answer.can());
        printList("Unclear:", answer.unclear());
        printPart("Why:", answer.why());
        boolean isProblem = !answer.level().equals("INFO");
        printPart(isProblem ? "Fix:" : "Tip:", answer.fix());
        if (!answer.command().isEmpty()) {
            System.out.println(INDENT + "> " + answer.command());
        }
        return isProblem ? 1 : 0;
    }

    /** Prints one more thing about the login of the AI. */
    static void printCareful(String text) {
        if (!text.isEmpty()) {
            printPart("Careful:", text);
        }
    }

    /** Prints the findings of one check. Returns how many of them are problems. */
    static int print(String title, List<Finding> findings) {
        printTitle(title);
        if (findings.isEmpty()) {
            System.out.println("OK: no problems found.");
            return 0;
        }

        int problems = 0;
        for (List<Finding> group : join(findings)) {
            Finding first = group.get(0);
            System.out.println("[" + first.level() + "] " + name(first));
            if (!first.account().equals(AccessRules.EVERYONE)) {
                printPart("Login:", showPlaces(group.stream().map(Report::host).toList()));
            }
            if (first.level().equals("INFO")) {
                // INFO is only good to know, so the report must not call it a problem.
                printPart("Note:", first.problem());
                printPart("Tip:", first.fix());
                printPart("Why:", first.why());
            } else {
                problems++;
                printPart("Problem:", first.problem());
                printPart("Why:", first.why());
                printPart("Fix:", first.fix());
            }
            for (Finding finding : group) {
                if (!finding.command().isEmpty()) {
                    System.out.println(INDENT + "> " + finding.command());
                }
            }
            System.out.println();
        }
        System.out.println("Problems to look at: " + problems);
        return problems;
    }

    /** Tells people what to do with the report. It comes last, because the end is what stays on the screen. */
    static void printNextSteps() {
        printTitle("What to do now");
        System.out.println("1. Start with DANGER, then WARNING, then the rest.");
        System.out.println("2. Not sure? Then change nothing yourself. Show this report to the person who looks after");
        System.out.println("   your database, such as the one who made your website, or the company that hosts it.");
        System.out.println("   Only show it to people you trust, because it shows your weak spots.");
        System.out.println("3. Want to do it yourself? Lines that start with > are commands for the database.");
        System.out.println("   Use them in the program where you look at your database. For example, in phpMyAdmin");
        System.out.println("   (XAMPP has it): click SQL, paste the command without the >, check it, and press Go.");
        System.out.println("   It may show \"#1046 No database selected\". Ignore that: the command still worked.");
        System.out.println("   No program like that? Then ask for help, as in step 2.");
    }

    static void printTitle(String title) {
        System.out.println();
        System.out.println(title);
        System.out.println("-".repeat(title.length()));
    }

    /** Entries of the same account with the same problem are joined into one. */
    static List<List<Finding>> join(List<Finding> findings) {
        Map<List<String>, List<Finding>> groups = new LinkedHashMap<>();
        for (Finding finding : findings) {
            List<String> key = List.of(finding.level(), name(finding), finding.problem(), finding.why(), finding.fix());
            groups.computeIfAbsent(key, unused -> new ArrayList<>()).add(finding);
        }
        return new ArrayList<>(groups.values());
    }

    /** For example: from the same computer as the database (written as 127.0.0.1, ::1, localhost) */
    private static String showPlaces(List<String> allHosts) {
        Map<String, List<String>> places = new LinkedHashMap<>();
        for (String host : allHosts) {
            places.computeIfAbsent(HostRules.fromWhere(host), unused -> new ArrayList<>())
                    .add(host.isEmpty() ? "nothing" : host);
        }
        List<String> parts = new ArrayList<>();
        places.forEach((words, hosts) -> parts.add(words + " (written as " + String.join(", ", hosts) + ")"));
        return String.join("\n", parts);
    }

    /** The name in 'name'@'place', without the quotes that only the database needs. */
    private static String name(Finding finding) {
        return showName(unquote(finding.account().substring(0, split(finding) + 1)));
    }

    /** The place in 'name'@'place'. */
    private static String host(Finding finding) {
        return unquote(finding.account().substring(split(finding) + 2));
    }

    private static String showName(String name) {
        return name.isEmpty() ? "(no name)" : name;
    }

    /** Where the name ends in 'name'@'place'. */
    private static int split(Finding finding) {
        return finding.account().lastIndexOf("'@'");
    }

    private static String unquote(String text) {
        return text.substring(1, text.length() - 1).replace("''", "'").replace("\\\\", "\\");
    }

    private static void printList(String label, List<String> items) {
        List<String> lines = new ArrayList<>();
        for (String item : items) {
            // A long list of names goes on below, so it does not run off the screen.
            String line = "-";
            for (String word : item.split(" ")) {
                if (line.length() + word.length() > MAX_WIDTH) {
                    lines.add(line);
                    line = " ";
                }
                line += " " + word;
            }
            lines.add(line);
        }
        if (!lines.isEmpty()) {
            printPart(label, String.join("\n", lines));
        }
    }

    private static void printPart(String label, String text) {
        System.out.println(String.format("  %-9s", label) + text.replace("\n", "\n" + INDENT));
    }
}
