import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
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

        List<List<Finding>> found = askTheTool(practice);
        for (int check = 0; check < found.size(); check++) {
            Map<String, String> said = found.get(check).stream()
                    .collect(Collectors.toMap(Finding::account, Finding::level));
            Set<String> accounts = new TreeSet<>(expected.keySet());
            accounts.addAll(said.keySet());
            for (String account : accounts) {
                String right = expected.containsKey(account) ? expected.get(account)[check] : "-";
                String level = said.getOrDefault(account, "-");
                int wrongBefore = practice.countWrong();
                practice.check(right.equals(level) || right.equals("?"), "check " + (check + 1) + ", " + account
                        + ": expected " + right + ", but the tool says " + level);
                practice.showAfterMistake(wrongBefore, practice.admin, "SHOW CREATE USER " + account);
                practice.showAfterMistake(wrongBefore, practice.admin, "SHOW GRANTS FOR " + account);
            }
            // Really try it: can you log in to the accounts of this computer without a password?
            if (check == 0) {
                for (String account : accounts) {
                    if (account.endsWith("'@'localhost'") && !account.startsWith("''")) {
                        int wrongBefore = practice.countWrong();
                        boolean opens = opensWithoutPassword(practice.port, account, said.containsKey(account));
                        practice.check(opens == said.containsKey(account), account
                                + (opens ? " opens" : " does not open") + " without a password, but the tool says "
                                + said.getOrDefault(account, "nothing"));
                        practice.showAfterMistake(wrongBefore, practice.admin, "SHOW CREATE USER " + account);
                    }
                }
            }
        }
        if (practice.isMariaDb("10.11")) {
            testRightsForEveryone(practice);
        }
        if (practice.isMySql("8.0")) {
            // MySQL can give a role to everyone at once. Then check 2 should warn about every account.
            practice.run("SET GLOBAL mandatory_roles = 'mysql_role'");
            List<Finding> warnings = askTheTool(practice).get(1);
            for (String account : List.of("'website'@'localhost'", "'password'@'localhost'")) {
                practice.check(warnings.stream().anyMatch(finding -> finding.account().equals(account)),
                        "everyone can read the scrambled passwords, but check 2 does not say that about " + account);
            }
            practice.run("SET GLOBAL mandatory_roles = ''");
        }
        testCommands(practice, found);
    }

    /** What the three checks find. */
    private static List<List<Finding>> askTheTool(Practice practice) throws SQLException {
        DatabaseChecks checks = new MySqlChecks();
        try (Connection admin = checks.logIn(
                Practice.HOST, practice.port, practice.adminName, practice.adminPassword)) {
            return List.of(checks.findAccountsWithoutPassword(admin), checks.findAccountsWithTooMuchAccess(admin),
                    checks.findAdminsWithWideLogin(admin));
        }
    }

    /** Uses the commands that the tool gives, and asks it again. The problems of checks 1 and 3 should be gone then. */
    private static void testCommands(Practice practice, List<List<Finding>> found) throws SQLException {
        for (int check : List.of(1, 0, 2)) { // check 2 goes first, because its commands only show something
            for (Finding finding : found.get(check)) {
                if (finding.command().isEmpty() || isRoot(finding)) {
                    continue;
                }
                String error = "";
                try {
                    for (String command : finding.command().split("(?<=;) ")) {
                        practice.run(command.replace(Finding.EXAMPLE_PASSWORD, Practice.PASSWORD));
                    }
                } catch (SQLException e) {
                    error = e.getMessage();
                }
                practice.check(error.isEmpty(), "check " + (check + 1) + ", " + finding.account()
                        + ": the command of the tool does not work: " + error);
            }
        }
        List<List<Finding>> after = askTheTool(practice);
        for (int check : List.of(0, 2)) {
            List<String> left = after.get(check).stream()
                    .filter(finding -> !finding.level().equals("INFO") && !isRoot(finding))
                    .map(Finding::account).toList();
            practice.check(left.isEmpty(), "check " + (check + 1) + " still finds these after the commands: " + left);
        }
    }

    /** This test itself uses root, so it leaves that account alone. */
    private static boolean isRoot(Finding finding) {
        return finding.account().startsWith("'root'@");
    }

    /** MariaDB can give rights to everyone at once, and calls that PUBLIC. Check 2 should warn about these. */
    private static void testRightsForEveryone(Practice practice) throws SQLException {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("SELECT ON mysql.*", "- WARNING -");
        expected.put("SELECT ON `my%`.*", "- WARNING -");
        expected.put("INSERT ON mysql.*", "- DANGER -");
        expected.put("PROCESS ON *.*", "- WARNING -");
        expected.put("FILE ON *.*", "- DANGER -");
        expected.put("admin_role", "- DANGER -"); // a group of rights, see the list
        expected.put("ALL ON practice_website.*", "- - -"); // for other databases, use the check of the AI
        for (Map.Entry<String, String> right : expected.entrySet()) {
            practice.run("GRANT " + right.getKey() + " TO PUBLIC");
            String said = askTheTool(practice).stream()
                    .map(found -> found.stream().filter(finding -> finding.account().equals("'PUBLIC'@''"))
                            .map(Finding::level).findFirst().orElse("-"))
                    .collect(Collectors.joining(" "));
            practice.check(said.equals(right.getValue()), "everyone has " + right.getKey() + ": expected "
                    + right.getValue() + ", but the tool says " + said);
            practice.run("REVOKE " + right.getKey() + " FROM PUBLIC");
        }
    }

    private static boolean opensWithoutPassword(String port, String account, boolean ifUnknown) {
        String user = account.substring(1, account.lastIndexOf("'@'")).replace("''", "'");
        try {
            Practice.open(port, user, "").close();
            return true;
        } catch (SQLException e) {
            // 1251: the driver does not know this way to log in, such as sha256_password. Then the test cannot try it.
            return e.getErrorCode() == 1251 && ifUnknown;
        }
    }
}
