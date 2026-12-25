import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Tests the three checks of the other accounts on a new practice database. See other-accounts.txt.
 * The tool should find every problem in that list, and it should say nothing about all other accounts.
 */
public class OtherAccountsTest {

    // The database gives one of these numbers if it does not have a way to log in, such as unix_socket on Windows.
    private static final Set<Integer> NOT_THERE = Set.of(1126, 1524);

    public static void main(String[] args) throws Exception {
        int result;
        try (Practice practice = new Practice(args[0])) {
            run(practice, practice.readList(args[1]));
            result = practice.finish();
        }
        System.exit(result);
    }

    private static void run(Practice practice, List<String[]> list) throws SQLException {
        Map<String, String[]> expected = new TreeMap<>();
        String here = practice.ask("SELECT LOWER(@@hostname)").get(0);
        for (String[] line : list) {
            String account = line[3].replace("HERE", here);
            try {
                for (String command : line[4].split("; ")) {
                    if (!command.isEmpty()) {
                        practice.run(Practice.fill(command, "ME", account).replace("SECRET", Practice.PASSWORD));
                    }
                }
                expected.put(account, line);
            } catch (SQLException e) {
                if (!NOT_THERE.contains(e.getErrorCode())) {
                    throw e;
                }
                System.out.println("SKIPPED: " + account + ", because this database cannot log in that way");
            }
        }

        DatabaseChecks checks = new MySqlChecks();
        List<List<Finding>> found;
        try (Connection admin = checks.logIn(
                Practice.HOST, practice.port, practice.adminName, practice.adminPassword)) {
            found = List.of(checks.findAccountsWithoutPassword(admin), checks.findAccountsWithTooMuchAccess(admin),
                    checks.findAdminsWithWideLogin(admin));
        }
        for (int check = 0; check < found.size(); check++) {
            Map<String, String> said = found.get(check).stream()
                    .collect(Collectors.toMap(Finding::account, Finding::level));
            Set<String> accounts = new TreeSet<>(expected.keySet());
            accounts.addAll(said.keySet());
            for (String account : accounts) {
                String right = expected.containsKey(account) ? expected.get(account)[check] : "-";
                String level = said.getOrDefault(account, "-");
                int wrongBefore = practice.countWrong();
                practice.check(right.equals(level), "check " + (check + 1) + ", " + account + ": expected " + right
                        + ", but the tool says " + level);
                practice.showAfterMistake(wrongBefore, practice.admin, "SHOW CREATE USER " + account);
                practice.showAfterMistake(wrongBefore, practice.admin, "SHOW GRANTS FOR " + account);
            }
            // Really try it: can you log in to the accounts of this computer without a password?
            if (check == 0) {
                for (String account : accounts) {
                    if (account.endsWith("'@'localhost'") && !account.startsWith("''")) {
                        int wrongBefore = practice.countWrong();
                        boolean opens = opensWithoutPassword(practice.port, account);
                        practice.check(opens == said.containsKey(account), account
                                + (opens ? " opens" : " does not open") + " without a password, but the tool says "
                                + said.getOrDefault(account, "nothing"));
                        practice.showAfterMistake(wrongBefore, practice.admin, "SHOW CREATE USER " + account);
                    }
                }
            }
        }
    }

    private static boolean opensWithoutPassword(String port, String account) {
        String user = account.substring(1, account.lastIndexOf("'@'")).replace("''", "'");
        try {
            DriverManager.getConnection("jdbc:mariadb://" + Practice.HOST + ":" + port + "/", user, "").close();
            return true;
        } catch (SQLException e) {
            return false;
        }
    }
}
