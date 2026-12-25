import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/**
 * The list of checks every database type must provide.
 * MySQL has its own version now. PostgreSQL and others can be added later.
 */
public interface DatabaseChecks {

    /** Logs in with a read only connection, so the database itself refuses changes to your data. */
    Connection logIn(String host, String port, String user, String password) throws SQLException;

    /** The main check. Log in as the AI for this one, not as an admin. */
    AiAccountRules.Answer findWhatAiCanDo(Connection connection) throws SQLException;

    /** The commands for a new account that can only read these tables. The tool shows them, and never runs them. */
    List<String> writeSafeAccount(String name, String computer, List<Place> tables);

    // The other checks look at all accounts, so they need an admin login.

    List<Finding> findAccountsWithoutPassword(Connection connection) throws SQLException;

    List<Finding> findAccountsWithTooMuchAccess(Connection connection) throws SQLException;

    List<Finding> findAdminsWithWideLogin(Connection connection) throws SQLException;
}
