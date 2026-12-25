import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Set;

/**
 * The accounts that need full access: root, and accounts that the computer or the database made for itself.
 * Check 2 must not call these a danger, because people could then break their database.
 */
public class SystemAccounts {

    // The ways to log in to the account that MariaDB makes on Linux. No password can ever fit 'invalid',
    // and unix_socket only lets in programs that the computer itself runs under the same name.
    private static final Set<String> WAYS_WITHOUT_PASSWORD =
            Set.of("mysql_native_password USING 'invalid'", "unix_socket");

    /** Returns a note about one of these accounts, or null for every other account. */
    static Finding describe(Connection connection, String account, boolean noPassword) {
        if (account.startsWith("'root'@")) {
            return new Finding("INFO", account,
                    "This is the main admin account, so full access is normal.",
                    "If a website or app logs in as root and is hacked, the attacker gets everything.",
                    "Use root only for admin work. Give each website or app its own account.", "");
        }
        // For the next two the name is not enough. A thief could choose such a name to hide, so look further.
        if (account.equals("'debian-sys-maint'@'localhost'") && !noPassword
                && isUbuntuOrDebian(readOne(connection, "SELECT CONCAT(VERSION(), ' ', @@version_comment)"))) {
            return new Finding("INFO", account,
                    "Ubuntu or Debian made this account to look after the database. Full access is normal.",
                    "The computer needs it, for example to stop the database.\n"
                            + "But if a website or app uses it and is hacked, the attacker gets everything.",
                    "Leave this account as it is, and never use it for a website or app.", "");
        }
        if (account.equals("'mysql'@'localhost'")
                && noPasswordWorks(readOne(connection, "SHOW CREATE USER " + account))) {
            return new Finding("INFO", account,
                    "MariaDB made this account itself, so full access is normal.",
                    "No password works for it now, so nobody can steal or guess one.",
                    "Leave this account as it is, and do not give it a password.", "");
        }
        // Homebrew is a program that installs other programs on a Mac.
        if (account.endsWith("'@'localhost'")
                && readOne(connection, "SELECT @@version_comment").equals("Homebrew")
                && noPasswordWorks(readOne(connection, "SHOW CREATE USER " + account))) {
            return new Finding("INFO", account,
                    "Homebrew makes such an account for the person who installs MariaDB. Then full access is normal.",
                    "No password works for it now, so nobody can steal or guess one.",
                    "Is this not your own name on this Mac? Then find out who uses it.\n"
                            + "Do not give this account a password.", "");
        }
        return null;
    }

    /** Ubuntu and Debian put their name in the version, for example 8.4.13-0ubuntu0.26.04.1 or 0+deb13u1. */
    static boolean isUbuntuOrDebian(String version) {
        return version.toLowerCase().matches(".*(ubuntu|debian|\\bubu\\d|\\bdeb\\d).*");
    }

    /** MariaDB shows all ways to log in like this: CREATE USER ... IDENTIFIED VIA unix_socket OR ed25519 USING '...' */
    static boolean noPasswordWorks(String createUser) {
        String[] parts = createUser.split(" IDENTIFIED VIA ", 2);
        return parts.length == 2 && WAYS_WITHOUT_PASSWORD.containsAll(List.of(parts[1].split(" OR ")));
    }

    /** Returns "" if the database cannot answer, because old versions do not know every question. */
    private static String readOne(Connection connection, String question) {
        try (Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(question)) {
            return row.next() ? row.getString(1) : "";
        } catch (SQLException e) {
            return ""; // Then check 2 calls the account a danger, which is the safe side.
        }
    }
}
