import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** The checks for MySQL and its close relative MariaDB. They only read, never change anything. */
public class MySqlChecks implements DatabaseChecks {

    // Login methods that use a password. With these, an empty password is a real danger.
    private static final Set<String> PASSWORD_LOGINS = Set.of(
            "", "mysql_native_password", "mysql_old_password",
            "caching_sha2_password", "sha256_password", "ed25519", "parsec");

    // Login methods that trust the computer's own login. With these, no password is normal.
    private static final Set<String> COMPUTER_LOGINS = Set.of(
            "auth_socket", "unix_socket", "named_pipe", "gssapi");

    @Override
    public Connection logIn(String host, String port, String user, String password) throws SQLException {
        Connection connection = connect(host, port, user, password);
        try (Statement statement = connection.createStatement()) {
            // From now on the database itself refuses changes to the data on this connection.
            statement.execute("SET SESSION TRANSACTION READ ONLY");
            return connection;
        } catch (SQLException e) {
            connection.close();
            throw e;
        }
    }

    /** Uses an encrypted connection if the database offers one. MySQL 8 wants that before it accepts a password. */
    private static Connection connect(String host, String port, String user, String password) throws SQLException {
        String address = "jdbc:mariadb://" + host + ":" + port + "/";
        Properties login = new Properties();
        login.setProperty("user", user);
        login.setProperty("password", password);
        login.setProperty("connectTimeout", "10000"); // 10 seconds
        // "trust" encrypts, but does not check if this is the real database. MySQL's own program works the same way,
        // unless you ask it to check.
        login.setProperty("sslMode", "trust");
        try {
            return DriverManager.getConnection(address, login);
        } catch (SQLNonTransientConnectionException e) {
            // This database offers no encryption, like the one in XAMPP. It has not seen the password yet.
            // (Or it could not be reached at all. Then the second try gives the same error.)
            login.setProperty("sslMode", "disable");
            if (HostRules.reach(host) == HostRules.Reach.THIS_COMPUTER) {
                // The driver may then ask the database for a key to scramble the password. Another computer
                // could answer with its own key, so only do this when the database is on this computer.
                login.setProperty("allowPublicKeyRetrieval", "true");
            }
            return DriverManager.getConnection(address, login);
        }
    }

    @Override
    public AiAccountRules.Answer findWhatAiCanDo(Connection connection) throws SQLException {
        return AiAccountRules.judge(MySqlAiCheck.readAccess(connection));
    }

    @Override
    public List<String> writeSafeAccount(String name, String computer, List<Place> tables) {
        String account = quote(name) + "@" + quote(computer);
        List<String> commands = new ArrayList<>();
        commands.add("CREATE USER " + account + " IDENTIFIED BY '" + Finding.EXAMPLE_PASSWORD + "';");
        for (Place table : tables) {
            commands.add("GRANT SELECT ON " + MySqlAiCheck.quoteTable(table) + " TO " + account + ";");
        }
        return commands;
    }

    @Override
    public List<Finding> findAccountsWithoutPassword(Connection connection) throws SQLException {
        boolean hasGlobalPriv = hasColumn(connection, "global_priv", "priv");
        List<String> questions = new ArrayList<>();
        questions.add(buildQuery(
                hasColumn(connection, "user", "is_role"),
                hasColumn(connection, "user", "account_locked"),
                hasGlobalPriv));
        if (hasGlobalPriv) {
            // In MariaDB an account can have more than one password. The question above only shows one of them.
            MySqlAiCheck.ask(connection, "SELECT MAX(JSON_LENGTH(priv, '$.auth_or')) FROM mysql.global_priv", row -> {
                for (int i = 0; i < row.getInt(1); i++) {
                    questions.add(buildQueryForPassword(i));
                }
            });
        }

        // An account can also use a login method that this database does not have, or that is off. For example
        // mysql_native_password, after an update to MySQL 9. Then nobody can log in to it.
        Set<String> methods = new HashSet<>(Set.of(""));
        MySqlAiCheck.ask(connection, "SELECT plugin_name FROM information_schema.plugins"
                + " WHERE plugin_type = 'AUTHENTICATION' AND plugin_status = 'ACTIVE'",
                row -> methods.add(row.getString(1).toLowerCase()));

        Map<String, Finding> findings = new LinkedHashMap<>();
        for (String question : questions) {
            MySqlAiCheck.ask(connection, question, row -> {
                String method = row.getString("plugin");
                if (method != null && !methods.contains(method.toLowerCase())) {
                    return;
                }
                Finding finding = judge(row.getString("user"), row.getString("host"), row.getString("plugin"),
                        row.getString("authentication_string"));
                if (finding != null) {
                    // One for each account is enough, and the most serious one counts.
                    findings.merge(finding.account(), finding, (one, two) -> one.level().equals("DANGER") ? one : two);
                }
            });
        }
        return List.copyOf(findings.values());
    }

    /** Builds the question for the database. MySQL and MariaDB store some details differently. */
    static String buildQuery(boolean hasRoles, boolean hasLockColumn, boolean hasGlobalPriv) {
        String sql = "SELECT user, host, plugin, authentication_string FROM mysql.user"
                + " WHERE " + mayBeEmpty("plugin", "authentication_string", hasGlobalPriv);
        // MariaDB marks roles (groups of permissions) here. Nobody can log in as a role.
        // BINARY avoids a text format error that MariaDB can give.
        if (hasRoles) {
            sql += " AND BINARY is_role = 'N'";
        }
        // Nobody can log in to a locked account. MySQL keeps the lock in this column...
        if (hasLockColumn) {
            sql += " AND account_locked = 'N'";
        }
        // ...and newer MariaDB versions keep it in a separate table.
        if (hasGlobalPriv) {
            sql += " AND NOT EXISTS (SELECT 1 FROM mysql.global_priv g"
                    + " WHERE g.user = mysql.user.user AND g.host = mysql.user.host"
                    + " AND JSON_VALUE(g.priv, '$.account_locked') = 1)";
        }
        return sql + " ORDER BY user, host";
    }

    /** The same question for accounts of MariaDB with more than one password. The first one is number 0. */
    private static String buildQueryForPassword(int number) {
        String plugin = "JSON_VALUE(priv, '$.auth_or[" + number + "].plugin')";
        String saved = "JSON_VALUE(priv, '$.auth_or[" + number + "].authentication_string')";
        return "SELECT user, host, " + plugin + " AS plugin, " + saved + " AS authentication_string"
                + " FROM mysql.global_priv WHERE " + plugin + " IS NOT NULL AND " + mayBeEmpty(plugin, saved, true)
                + " AND IFNULL(JSON_VALUE(priv, '$.account_locked'), 0) <> 1 ORDER BY user, host";
    }

    /** Only reads the scrambled passwords that this tool needs: the empty ones, and those that hide an empty one. */
    private static String mayBeEmpty(String plugin, String saved, boolean isNewMariaDb) {
        return "(" + saved + " IS NULL OR LENGTH(" + saved + ") = 0"
                // Newer MariaDB versions also scramble an empty password, if the account uses one of these.
                + (isNewMariaDb ? " OR BINARY LOWER(" + plugin + ") IN ('ed25519', 'parsec')" : "") + ")";
    }

    /** Decides whether the password of one account is a problem. Returns null if it is fine. */
    static Finding judge(String user, String host, String plugin, String savedPassword) {
        String login = plugin == null ? "" : plugin.toLowerCase();
        String saved = savedPassword == null ? "" : savedPassword;
        String account = quote(user) + "@" + quote(host);

        if (COMPUTER_LOGINS.contains(login)) {
            return null;
        }
        if (!PASSWORD_LOGINS.contains(login)) {
            return new Finding("CHECK BY HAND", account,
                    "This account has no password saved and uses a login method this tool does not know: " + plugin,
                    "It may be safe, but the tool cannot tell.",
                    "Look up this login method and check that it is protected.", "");
        }
        EmptyPassword.Answer isEmpty = EmptyPassword.check(login, saved);
        if (isEmpty == EmptyPassword.Answer.NO) {
            return null;
        }
        if (isEmpty == EmptyPassword.Answer.CANNOT_TELL) {
            return new Finding("CHECK BY HAND", account,
                    "This tool cannot tell if this account has a password. Its login method is " + plugin + ".",
                    "Without a password, others may be able to log in.",
                    "Try to log in as this account without a password. That should not work.", "");
        }
        if (user == null || user.isEmpty()) {
            return new Finding("DANGER", account,
                    "This account has no name and no password.",
                    "People may be able to log in without saying who they are.",
                    "If nothing uses it, remove it:", "DROP USER " + account + ";");
        }
        return new Finding("DANGER", account,
                "This account has no password.",
                HostRules.whoCanLogIn(host) + " can log in as this account.",
                "First find out which website or app uses this account, because it needs the new password too.\n"
                        + Finding.HOW_TO_FIND_OUT + "\n"
                        + "Then choose a strong new password, and put it in place of "
                        + Finding.EXAMPLE_PASSWORD + " here:",
                "ALTER USER " + account + " IDENTIFIED BY '" + Finding.EXAMPLE_PASSWORD + "';");
    }

    /** Reads what every account that can log in is allowed to do. Checks 2 and 3 both use this. */
    private static Map<String, AccessRules.Access> readAccess(Connection connection) throws SQLException {
        Set<String> cannotLogIn = findAccountsThatCannotLogIn(connection);
        Map<String, Set<String>> serverRights = new TreeMap<>();
        Set<String> canShare = new HashSet<>();
        Map<String, Map<String, Set<String>>> databaseRights = new TreeMap<>();

        try (Statement statement = connection.createStatement()) {
            // Question 1: what can each account do on the whole server?
            try (ResultSet row = statement.executeQuery(
                    "SELECT grantee, privilege_type, is_grantable FROM information_schema.user_privileges")) {
                while (row.next()) {
                    String account = row.getString(1);
                    serverRights.computeIfAbsent(account, key -> new TreeSet<>()).add(row.getString(2));
                    if ("YES".equals(row.getString(3))) {
                        canShare.add(account);
                    }
                }
            }
            // Question 2: what can each account do in each database?
            try (ResultSet row = statement.executeQuery(
                    "SELECT grantee, table_schema, privilege_type FROM information_schema.schema_privileges")) {
                while (row.next()) {
                    databaseRights.computeIfAbsent(row.getString(1), key -> new TreeMap<>())
                            .computeIfAbsent(row.getString(2), key -> new TreeSet<>())
                            .add(row.getString(3));
                }
            }
        }

        Set<String> accounts = new TreeSet<>(serverRights.keySet());
        accounts.addAll(databaseRights.keySet());
        accounts.removeAll(cannotLogIn);

        String rolesOfEveryone = MySqlAiCheck.readMandatoryRoles(connection);
        Map<String, AccessRules.Access> result = new TreeMap<>();
        for (String account : accounts) {
            AccessRules.Access access = new AccessRules.Access(
                    serverRights.getOrDefault(account, Set.of()),
                    canShare.contains(account),
                    databaseRights.getOrDefault(account, Map.of()), List.of());
            try {
                AccessRules.Access withRoles = readGrants(connection, quoteGrantee(account), rolesOfEveryone);
                result.put(account, withRoles.roles().isEmpty() ? access : withRoles);
            } catch (SQLException e) {
                result.put(account, access); // these rights are still there, but the account itself is gone
            }
        }
        return result;
    }

    /**
     * Reads the rights of one account, with those of its roles. A role is a group of rights that the account can
     * switch on. The lists above leave those out. A role can also hold other roles, so go on until all are read.
     */
    private static AccessRules.Access readGrants(Connection connection, String account, String rolesOfEveryone)
            throws SQLException {
        AiAccess access = new AiAccess("", "", "", "");
        // Check 2 only looks at the whole server, and at the database with the accounts.
        List<Place> tables = List.of(new Place("mysql", "user", null, false));
        if (!rolesOfEveryone.isEmpty()) {
            // The setting is a list of roles, just like in a line of SHOW GRANTS.
            GrantLine.addTo(access, "GRANT " + rolesOfEveryone + " TO " + account, tables);
        }
        List<String> toRead = new ArrayList<>(List.of(account));
        toRead.addAll(access.roles);
        for (int i = 0; i < toRead.size(); i++) {
            MySqlAiCheck.ask(connection, "SHOW GRANTS FOR " + toRead.get(i),
                    row -> GrantLine.addTo(access, row.getString(1), tables));
            access.roles.stream().filter(role -> !toRead.contains(role)).forEach(toRead::add);
        }
        Map<String, Set<String>> databaseRights = new TreeMap<>();
        access.places.forEach((place, rights) -> {
            if (place.isWholeDatabase()) {
                databaseRights.put(place.database(), rights);
            }
        });
        return new AccessRules.Access(access.serverRights, access.serverRights.contains("GRANT OPTION"),
                databaseRights, List.copyOf(access.roles));
    }

    /** MariaDB 10.11 and newer can give rights to everyone at once. It calls that PUBLIC, and keeps it like a role. */
    private static AccessRules.Access readRightsOfEveryone(Connection connection) throws SQLException {
        List<String> found = new ArrayList<>();
        if (hasColumn(connection, "user", "is_role")) {
            MySqlAiCheck.ask(connection, "SELECT user FROM mysql.user WHERE user = 'PUBLIC' AND BINARY is_role = 'Y'",
                    row -> found.add(row.getString(1)));
        }
        return found.isEmpty() ? new AccessRules.Access(Set.of(), false, Map.of(), List.of())
                : readGrants(connection, "PUBLIC", "");
    }

    @Override
    public List<Finding> findAccountsWithTooMuchAccess(Connection connection) throws SQLException {
        Set<String> withoutPassword = accountsWithoutPassword(connection);
        List<Finding> dangers = new ArrayList<>();
        List<Finding> warnings = new ArrayList<>();
        List<Finding> notes = new ArrayList<>();
        Finding everyone = AccessRules.judge(AccessRules.EVERYONE, readRightsOfEveryone(connection));
        if (everyone != null) {
            (everyone.level().equals("DANGER") ? dangers : warnings).add(everyone);
        }
        for (Map.Entry<String, AccessRules.Access> entry : readAccess(connection).entrySet()) {
            String account = quoteGrantee(entry.getKey());
            Finding finding = AccessRules.judge(account, entry.getValue());
            if (finding == null) {
                continue;
            }
            Finding note = SystemAccounts.describe(connection, account, withoutPassword.contains(account));
            if (note != null) {
                notes.add(note);
            } else if (finding.level().equals("DANGER")) {
                dangers.add(finding);
            } else {
                warnings.add(finding);
            }
        }

        // The most serious problems come first.
        List<Finding> findings = new ArrayList<>(dangers);
        findings.addAll(warnings);
        findings.addAll(notes);
        return findings;
    }

    @Override
    public List<Finding> findAdminsWithWideLogin(Connection connection) throws SQLException {
        Set<String> withoutPassword = accountsWithoutPassword(connection);
        Map<String, String> settings = readNetworkSettings(connection);
        boolean onlyThisComputer = HostRules.onlyAcceptsThisComputer(
                settings.get("skip_networking"), settings.get("bind_address"));

        List<Finding> findings = new ArrayList<>();
        for (Map.Entry<String, AccessRules.Access> entry : readAccess(connection).entrySet()) {
            String grantee = entry.getKey();
            String user = userOf(grantee);
            String host = hostOf(grantee);

            // An admin is an account that could take over the server. That includes root and other system accounts.
            Finding access = AccessRules.judge(grantee, entry.getValue());
            if (access == null || !access.level().equals("DANGER")) {
                continue;
            }
            String account = quote(user) + "@" + quote(host);
            Finding finding = HostRules.judge(account, user, host, withoutPassword.contains(account), onlyThisComputer);
            if (finding != null) {
                findings.add(finding);
            }
        }
        // The most serious problems come first.
        findings.sort(Comparator.comparingInt(
                (Finding finding) -> List.of("DANGER", "WARNING", "INFO").indexOf(finding.level())));
        return findings;
    }

    /** The accounts that check 1 calls a DANGER. */
    private Set<String> accountsWithoutPassword(Connection connection) throws SQLException {
        Set<String> accounts = new HashSet<>();
        for (Finding finding : findAccountsWithoutPassword(connection)) {
            if (finding.level().equals("DANGER")) {
                accounts.add(finding.account());
            }
        }
        return accounts;
    }

    /** Reads the settings that decide if other computers can connect at all. */
    private static Map<String, String> readNetworkSettings(Connection connection) throws SQLException {
        Map<String, String> settings = new HashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(
                     "SHOW VARIABLES WHERE Variable_name IN ('bind_address', 'skip_networking')")) {
            while (row.next()) {
                settings.put(row.getString(1).toLowerCase(), row.getString(2));
            }
        }
        return settings;
    }

    /** Locked accounts and roles (groups of permissions) cannot log in, so checks 2 and 3 skip them. */
    private static Set<String> findAccountsThatCannotLogIn(Connection connection) throws SQLException {
        List<String> questions = new ArrayList<>();
        // These two only make sure that our login may read all accounts. Without that, the report could miss some.
        // To see everyone's rights it must be allowed to read the whole mysql database, so we also try "func".
        questions.add("SELECT user, host FROM mysql.user WHERE 1 = 0");
        questions.add("SELECT name, type FROM mysql.func WHERE 1 = 0");
        if (hasColumn(connection, "user", "is_role")) {
            questions.add("SELECT user, host FROM mysql.user WHERE BINARY is_role = 'Y'");
        }
        if (hasColumn(connection, "user", "account_locked")) {
            questions.add("SELECT user, host FROM mysql.user WHERE account_locked = 'Y'");
        }
        if (hasColumn(connection, "global_priv", "priv")) {
            questions.add("SELECT user, host FROM mysql.global_priv"
                    + " WHERE JSON_VALUE(priv, '$.account_locked') = 1");
        }
        Set<String> accounts = new HashSet<>();
        try (Statement statement = connection.createStatement()) {
            for (String question : questions) {
                try (ResultSet row = statement.executeQuery(question)) {
                    while (row.next()) {
                        accounts.add("'" + row.getString(1) + "'@'" + row.getString(2) + "'");
                    }
                }
            }
        }
        return accounts;
    }

    private static boolean hasColumn(Connection connection, String table, String column) throws SQLException {
        String sql = "SELECT COUNT(*) FROM information_schema.columns"
                + " WHERE table_schema = 'mysql' AND table_name = ? AND column_name = ?";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, table);
            statement.setString(2, column);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1) > 0;
            }
        }
    }

    /** The database lists an account as 'user'@'host'. This is the first part. */
    private static String userOf(String grantee) {
        return grantee.substring(1, grantee.lastIndexOf("'@'"));
    }

    /** The second part of 'user'@'host': where the account may log in from. */
    private static String hostOf(String grantee) {
        return grantee.substring(grantee.lastIndexOf("'@'") + 3, grantee.length() - 1);
    }

    /** This makes both parts of 'user'@'host' safe to use in a command. */
    private static String quoteGrantee(String grantee) {
        return quote(userOf(grantee)) + "@" + quote(hostOf(grantee));
    }

    private static String quote(String text) {
        String safe = text == null ? "" : text.replace("\\", "\\\\").replace("'", "''");
        return "'" + safe + "'";
    }
}
