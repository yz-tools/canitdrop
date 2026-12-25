import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What both tests need: an admin login on a practice database, the lists of accounts, and a count of the mistakes. */
public class Practice implements AutoCloseable {

    static final String HOST = "127.0.0.1";

    // The driver can use another address of this same computer. To the database, that looks like another computer.
    static final String FROM_ELSEWHERE = "/?localSocketAddress=127.0.0.2&nothing=";

    // All practice accounts get this password. It is a new one each time.
    static final String PASSWORD = UUID.randomUUID().toString();

    // In front of a line of a list. MariaDB: only for that database. MariaDB 10.5+: only from this version on.
    // MySQL 8.0-8.3: only for these versions.
    private static final Pattern ONLY_FOR = Pattern.compile("(MySQL|MariaDB)(?: ([\\d.]+)(?:\\+|-([\\d.]+)))?\\s+(.*)");

    final Connection admin;
    final String adminName = "root";
    final String adminPassword = System.getenv().getOrDefault("PRACTICE_ROOT_PASSWORD", "");
    final String port;
    private final String product;
    private final int version;
    private int compared = 0;
    private int wrong = 0;

    // After this many mistakes, a test only counts them. A longer list helps nobody.
    private static final int SHOW_AT_MOST = 40;

    Practice(String port) throws SQLException {
        this.port = port;
        admin = open(port, adminName, adminPassword);
        String text = ask("SELECT VERSION()").get(0);
        product = text.contains("MariaDB") ? "MariaDB" : "MySQL";
        version = number(text);
        System.out.println("The database: " + product + " " + text);
    }

    /** Is this MySQL, and at least this version? */
    boolean isMySql(String from) {
        return product.equals("MySQL") && version >= number(from);
    }

    /** Is this MariaDB, and at least this version? */
    boolean isMariaDb(String from) {
        return product.equals("MariaDB") && version >= number(from);
    }

    /** A role is a group of rights. Old versions of MySQL do not have those. */
    boolean hasRoles() {
        return isMariaDb("10.0") || isMySql("8.0");
    }

    /** Turns 10.11 into 1011, and 8.4.13 into 804. */
    private static int number(String version) {
        String[] parts = version.split("[.-]");
        return Integer.parseInt(parts[0]) * 100 + Integer.parseInt(parts[1]);
    }

    /** Logs in the way a normal program does, and not the way the tool does. */
    static Connection open(String port, String user, String password) throws SQLException {
        Properties login = new Properties();
        login.setProperty("user", user);
        login.setProperty("password", password);
        login.setProperty("allowPublicKeyRetrieval", "true"); // MySQL wants this if the connection is not encrypted
        return DriverManager.getConnection("jdbc:mariadb://" + HOST + ":" + port + "/", login);
    }

    /** Runs one command as the admin. */
    void run(String command) throws SQLException {
        try (Statement statement = admin.createStatement()) {
            statement.execute(command);
        }
    }

    /** Asks the database something as the admin, and gives back the first column of the answer. */
    List<String> ask(String question) throws SQLException {
        return ask(admin, question);
    }

    static List<String> ask(Connection connection, String question) throws SQLException {
        List<String> answers = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery(question)) {
            while (row.next()) {
                answers.add(row.getString(1));
            }
        }
        return answers;
    }

    /** Reads a list of accounts. It leaves out the lines that are not for this database. */
    List<String[]> readList(String file) throws IOException {
        List<String[]> lines = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of(file))) {
            Matcher only = ONLY_FOR.matcher(line);
            if (only.matches()) {
                if (!only.group(1).equals(product) || only.group(2) != null && version < number(only.group(2))
                        || only.group(3) != null && version > number(only.group(3))) {
                    continue;
                }
                line = only.group(4);
            }
            // CREATE ROLE writer, or GRANT writer TO ME. A normal right also says ON what.
            boolean needsRole = line.matches("ROLE .*|.*(CREATE ROLE|GRANT \\S+ TO) .*");
            if (!line.isBlank() && !line.startsWith("#") && (hasRoles() || !needsRole)) {
                lines.add(line.split("\\s*\\|\\s*", -1));
            }
        }
        return lines;
    }

    /** Counts one comparison, and tells what is wrong. */
    void check(boolean right, String what) {
        compared++;
        if (!right && ++wrong <= SHOW_AT_MOST) {
            System.out.println("WRONG: " + what);
        }
    }

    /** Shows what the database says itself, to understand a mistake. It leaves out the scrambled passwords. */
    void showAfterMistake(int wrongBefore, Connection connection, String question) {
        if (wrong == wrongBefore || wrongBefore >= SHOW_AT_MOST) {
            return;
        }
        try {
            for (String line : ask(connection, question)) {
                System.out.println("       " + line.replaceAll("(PASSWORD|USING|AS) '[^']*'", "$1 '...'"));
            }
        } catch (SQLException e) {
            System.out.println("       " + e.getMessage());
        }
    }

    int countWrong() {
        return wrong;
    }

    /** The last line of a test. Gives back 0 if everything was right, and else 1. */
    int finish() {
        System.out.println(wrong == 0 ? "ALL RIGHT: " + compared + " comparisons"
                : "MISTAKES: " + wrong + " of " + compared + " comparisons");
        return wrong == 0 ? 0 : 1;
    }

    /** Puts the real name of an account in a command, in the place of a word such as ME. */
    static String fill(String command, String word, String account) {
        return command.replaceAll("\\b" + word + "\\b", Matcher.quoteReplacement(account));
    }

    static String quote(String text) {
        return "'" + text.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    @Override
    public void close() throws SQLException {
        admin.close();
    }
}
