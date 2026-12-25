import java.io.Console;
import java.sql.Connection;
import java.sql.SQLException;

/** Asks the questions and shows the answers: first about the AI, with its own login. The other checks are an extra. */
public class Main {

    // Give every new file for other people a new number. Then you know which one they have.
    private static final String VERSION = "0.1.3";

    static void run(Console console) {
        System.out.println("=== Can It Drop? (version " + VERSION + ") ===");
        System.out.println("What could your AI do with your data? This tool only looks, and changes nothing.");
        System.out.println("Only check databases you own or have permission to check.");
        System.out.println();
        System.out.println("Type the login that your AI uses. Look in your AI's settings, for example at MYSQL_USER.");
        System.out.println("Do this on the computer where your AI runs. Elsewhere the answer can be different.");

        DatabaseChecks checks = new MySqlChecks();
        int problems = 0;
        boolean failed = false;
        try {
            String host = ask(console, "Host [localhost]: ", "localhost");
            String port = ask(console, "Port [3306]: ", "3306");
            String aiUser = ask(console, "User (press Enter to skip the AI check): ", "");
            if (aiUser.isEmpty()) {
                System.out.println("The AI check was skipped, because you gave no user.");
            } else {
                String password = askPassword(console);
                AiAccountRules.Answer answer;
                try (Connection connection = checks.logIn(host, port, aiUser, password)) {
                    answer = checks.findWhatAiCanDo(connection);
                }
                problems += Report.printAnswer(answer);
                Report.printCareful(SafeAccount.findPasswordProblem(password, answer.access().host));
                if (!answer.level().equals("INFO")) {
                    SafeAccount.offer(answer.access(), checks, question -> ask(console, question, ""));
                }
            }

            System.out.println();
            System.out.println("Also check the other accounts? That needs an admin login, such as root.");
            if (ask(console, "Type y for yes, or press Enter to stop: ", "").toLowerCase().startsWith("y")) {
                String admin = ask(console, "Admin user [root]: ", "root");
                try (Connection connection = checks.logIn(host, port, admin, askPassword(console))) {
                    problems += Report.print("Check 1: accounts with no password",
                            checks.findAccountsWithoutPassword(connection));
                    problems += Report.print("Check 2: accounts with more access than they may need",
                            checks.findAccountsWithTooMuchAccess(connection));
                    problems += Report.print("Check 3: admin accounts that can log in from other computers",
                            checks.findAdminsWithWideLogin(connection));
                }
            }
        } catch (SQLException e) {
            failed = true;
            System.out.println();
            System.out.println("The check could not finish: " + e.getMessage());
            System.out.println("Things to look at:");
            System.out.println("- Is the database started?");
            System.out.println("- Are the host, port, user and password right?");
            System.out.println("- For the other accounts: may this user read the built-in mysql database?");
        }

        // An answer that was already given still counts, also when a later check could not finish.
        if (problems > 0) {
            Report.printNextSteps();
        }
        if (failed) {
            System.exit(1);
        }
    }

    private static String ask(Console console, String question, String normal) {
        String answer = console.readLine("%s", question);
        return answer == null || answer.isBlank() ? normal : answer.trim();
    }

    private static String askPassword(Console console) {
        char[] password = console.readPassword("Password (hidden, press Enter if none): ");
        return password == null ? "" : new String(password);
    }
}
