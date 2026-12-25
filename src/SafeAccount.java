import java.io.Console;
import java.nio.charset.Charset;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Helps to make a safe account for the AI. It asks which tables the AI may read, and shows the commands for that.
 * It never runs them. Someone with an admin login has to do that.
 */
public class SafeAccount {

    private static final String NORMAL_NAME = "ai_reader";

    /** Asks the questions and shows the commands. "ask" shows one question and gives back what was typed. */
    static void offer(AiAccess access, DatabaseChecks checks, UnaryOperator<String> ask) {
        List<Place> tables = access.tables.stream().filter(table -> canShow(table.fullName())).toList();
        if (tables.isEmpty()) {
            return; // there is nothing to choose from
        }
        Report.printTitle("A safe account for your AI");
        System.out.println("The tool can write commands for a new account that can only read the tables you choose.");
        System.out.println("It only shows them. Nothing changes until someone uses them.");
        int leftOut = access.tables.size() - tables.size();
        if (leftOut > 0) {
            System.out.println("Not in the list: " + leftOut + (leftOut == 1 ? " table" : " tables")
                    + " with letters in the name that this window cannot show.");
        }

        List<Place> databases = tables.stream()
                .map(table -> new Place(table.database(), null, null, false)).distinct().toList();
        if (databases.size() > 1) {
            Set<String> needed = choose("Which databases does your AI need?", databases, ask).stream()
                    .map(Place::database).collect(Collectors.toSet());
            tables = tables.stream().filter(table -> needed.contains(table.database())).toList();
        }
        if (!tables.isEmpty()) {
            tables = choose("Which tables may your AI read? Leave out private data, such as customer details.",
                    tables, ask);
        }
        if (tables.isEmpty()) {
            System.out.println("Skipped. Run this tool again if you want a safe account later.");
            return;
        }

        String name = askName(access.user, ask);
        System.out.println();
        System.out.println("These commands make the account. They belong together, so copy them all:");
        System.out.println();
        checks.writeSafeAccount(name, access.computer, tables).forEach(System.out::println);
        System.out.println();
        System.out.println("1. Change " + Finding.EXAMPLE_PASSWORD + " to a strong new password."
                + " Use only letters, numbers, - and _ in it.");
        System.out.println("2. Use the commands with an admin login, such as root. The end of this report says where.");
        System.out.println("   Do you see an error? Then stop, unless it is #1046 (that one does no harm).");
        System.out.println("   If it is about CREATE USER, the name may be taken."
                + " Then run this tool again with another name.");
        System.out.println("3. Put the new name and password in your AI's settings. Leave the old account as it is,");
        System.out.println("   because your website or an app may still use it.");
        System.out.println("4. Run this tool again with the new login. It should say:");
        System.out.println("   " + AiAccountRules.canOnlyRead(tables.size()));
        System.out.println("The new account only works from this computer (written as " + access.computer + ").");
    }

    /** People copy these commands, so they must see exactly what they copy. Some letters are invisible, for example. */
    private static boolean canShow(String name) {
        Console console = System.console();
        Charset letters = console == null ? Charset.defaultCharset() : console.charset();
        return letters.newEncoder().canEncode(name) && !name.matches("(?s).*\\p{C}.*");
    }

    /** Shows a numbered list, and asks until the answer is clear. Returns nothing if the person skips it. */
    private static List<Place> choose(String question, List<Place> places, UnaryOperator<String> ask) {
        System.out.println();
        System.out.println(question);
        for (int i = 0; i < places.size(); i++) {
            System.out.printf("%4d  %s%n", i + 1, places.get(i).fullName());
        }
        while (true) {
            String answer = ask.apply("Type the numbers with a comma between them, or press Enter to skip: ");
            if (answer.isEmpty()) {
                return List.of();
            }
            SortedSet<Integer> numbers = readNumbers(answer, places.size());
            if (!numbers.isEmpty()) {
                return numbers.stream().map(number -> places.get(number - 1)).toList();
            }
            System.out.println("Please type only numbers from the list, for example "
                    + (places.size() > 1 ? "1,2" : "1"));
        }
    }

    /** Understands an answer like 1,3. The result is empty if there is anything else in it. */
    static SortedSet<Integer> readNumbers(String answer, int highest) {
        SortedSet<Integer> numbers = new TreeSet<>();
        for (String part : answer.trim().split("[, ]+")) {
            int number = part.matches("[0-9]{1,6}") ? Integer.parseInt(part) : 0;
            if (number < 1 || number > highest) {
                return new TreeSet<>();
            }
            numbers.add(number);
        }
        return numbers;
    }

    private static String askName(String oldName, UnaryOperator<String> ask) {
        String normal = oldName.equalsIgnoreCase(NORMAL_NAME) ? NORMAL_NAME + "2" : NORMAL_NAME;
        while (true) {
            String name = ask.apply("Name for the new account [" + normal + "]: ");
            if (name.isEmpty()) {
                return normal;
            }
            if (name.equalsIgnoreCase(oldName)) {
                // The database can mix the rights of two accounts with the same name.
                System.out.println("Your AI uses that name now. Please choose a new one.");
            } else if (name.matches("[A-Za-z0-9_-]{1,32}")) {
                return name;
            } else {
                System.out.println("Please use only letters, numbers, - and _. The longest name is 32 letters.");
            }
        }
    }

    /** A login that others can use or guess is not safe, whatever it may do. Returns nothing if there is no problem. */
    static String findPasswordProblem(String password, String host) {
        if (password.isEmpty()) {
            return "This login has no password. " + HostRules.whoCanLogIn(host) + " can use it.\n"
                    + "The check of the other accounts, below, says how to change that.";
        }
        if (password.equals(Finding.EXAMPLE_PASSWORD)) {
            return "This is the example password from this tool, so others can guess it. Choose your own.";
        }
        return "";
    }
}
