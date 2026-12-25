import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Tests the AI check with many practice accounts, that all have other rights. See practice-accounts.txt.
 * For each account it asks the tool what an AI could do. Then it logs in with the same account, really tries to read,
 * add, change and delete data, and compares that with the answer of the tool.
 *
 * Only use this on a new practice database, because it deletes data. It stops if it finds other data.
 */
public class AiLoginTest {

    // These numbers mean "you may not do this". With any other error, the account was allowed to try.
    private static final Set<Integer> NOT_ALLOWED = Set.of(1044, 1142, 1143, 1227, 1370);

    // From good to bad.
    private static final List<String> LEVELS = List.of("INFO", "WARNING", "CHECK BY HAND", "DANGER");

    /** A practice table: the columns to try, and the commands that make it again after a test has broken it. */
    private record Table(String name, List<String> columns, List<String> commands) {
    }

    private final Practice practice;
    private final List<Table> tables = new ArrayList<>(List.of(
            table("shop.customers", "id INT PRIMARY KEY, email VARCHAR(50), phone VARCHAR(20)",
                    "(1, 'a@example.com', '111'), (2, 'b@example.com', '222')"),
            table("shop.products", "id INT PRIMARY KEY, name VARCHAR(50)", "(1, 'pen'), (2, 'book')"),
            table("shop.orders", "id INT PRIMARY KEY, customer_id INT", "(1, 1), (2, 2)"),
            table("shop_old.orders", "id INT PRIMARY KEY, customer_id INT", "(1, 1)"),
            table("one_shop.only_one", "id INT PRIMARY KEY, name VARCHAR(50)", "(1, 'a')"),
            new Table("shop.price_list", List.of("id", "name"),
                    List.of("CREATE OR REPLACE VIEW shop.price_list AS SELECT id, name FROM shop.products"))));

    private AiLoginTest(Practice practice) {
        this.practice = practice;
    }

    public static void main(String[] args) throws Exception {
        int result;
        try (Practice practice = new Practice(args[0])) {
            new AiLoginTest(practice).run(args[1]);
            result = practice.finish();
        }
        System.exit(result);
    }

    private void run(String file) throws Exception {
        List<String> others = practice.ask("SELECT schema_name FROM information_schema.schemata WHERE schema_name"
                + " NOT IN ('information_schema', 'mysql', 'performance_schema', 'sys', 'test')");
        others.addAll(practice.ask("SELECT table_name FROM information_schema.tables WHERE table_schema = 'test'"));
        if (!others.isEmpty()) {
            throw new IllegalStateException("Stopped, because this is not an empty practice database: " + others);
        }
        // MariaDB lets every account use the database "test". Some installations leave that out.
        if (practice.ask("SELECT db FROM mysql.db WHERE db = 'test' AND user IN ('', 'PUBLIC')").isEmpty()) {
            throw new IllegalStateException("Stopped, because this database has no open database \"test\"");
        }

        makeShop();
        List<String[]> accounts = makeAccounts(practice.readList(file));
        round(accounts, "the database \"test\" is open for everyone, but empty", "INFO");

        makeOpenTables();
        round(accounts, "there is a table in the database \"test\"", "INFO");

        if (practice.version >= 1011) {
            practice.run("DROP DATABASE test");
            tables.removeIf(table -> table.name().startsWith("test."));
            practice.run("GRANT SELECT ON shop_old.* TO PUBLIC");
            round(accounts, "everyone can read a database", "WARNING");
            // With only DELETE here, the tool does not notice that ai_mix_alter can also change this table.
            // That is the same limit as for ai_mix_unseen in the list. The answer is DANGER in both cases.
            practice.run("GRANT UPDATE, DELETE ON shop.orders TO PUBLIC");
            round(accounts, "everyone can change and delete the data in a table", "DANGER");
            practice.run("REVOKE SELECT ON shop_old.* FROM PUBLIC");
            practice.run("REVOKE UPDATE, DELETE ON shop.orders FROM PUBLIC");

            // For these, the accounts with a good answer are enough.
            accounts.removeIf(account -> !account[0].equals("INFO"));
            practice.run("GRANT SELECT ON *.* TO PUBLIC");
            round(accounts, "everyone can read every database", "WARNING");
            practice.run("REVOKE SELECT ON *.* FROM PUBLIC");
            practice.run("GRANT writer TO PUBLIC");
            round(accounts, "everyone has a role that can delete data", "DANGER");
            practice.run("REVOKE writer FROM PUBLIC");
            practice.run("GRANT EXECUTE ON PROCEDURE shop.wipe TO PUBLIC");
            round(accounts, "everyone can start a program that deletes data", "CHECK BY HAND");
        }
    }

    private static Table table(String name, String columns, String rows) {
        return new Table(name, Stream.of(columns.split(", ")).map(column -> column.split(" ")[0]).toList(),
                List.of("CREATE OR REPLACE TABLE " + name + " (" + columns + ")",
                        "INSERT INTO " + name + " VALUES " + rows));
    }

    private void make(Table table) throws SQLException {
        for (String command : table.commands()) {
            practice.run(command);
        }
    }

    private void makeShop() throws SQLException {
        for (String database : List.of("shop", "shop_old", "one_shop")) {
            practice.run("CREATE DATABASE " + database);
        }
        for (Table table : tables) {
            make(table);
        }
        practice.run("CREATE PROCEDURE shop.wipe() DELETE FROM shop.customers");
        // Some installations also make accounts without a name. Then the database can pick the wrong account.
        for (String host : practice.ask("SELECT host FROM mysql.user WHERE user = ''")) {
            practice.run("DROP USER ''@" + Practice.quote(host));
        }
    }

    /** Makes the roles and the accounts of the list. Gives back the accounts. */
    private List<String[]> makeAccounts(List<String[]> list) throws SQLException {
        List<String[]> accounts = new ArrayList<>();
        for (String[] line : list) {
            boolean isRole = line[0].equals("ROLE");
            String name = Practice.quote(line[1]);
            String me = isRole ? name : name + "@'localhost'";
            String other = name + "@'%'";
            if (isRole) {
                practice.run("CREATE ROLE " + me);
            } else {
                accounts.add(line);
                practice.run("CREATE USER " + me + " IDENTIFIED BY '" + Practice.PASSWORD + "'");
                if (line[0].contains("/")) {
                    practice.run("CREATE USER " + other + " IDENTIFIED BY '" + Practice.PASSWORD + "'");
                }
            }
            for (String command : line[2].split("; ")) {
                if (!command.isEmpty()) {
                    practice.run(Practice.fill(Practice.fill(command, "OTHER", other), "ME", me));
                }
            }
        }
        return accounts;
    }

    /**
     * Adds a table to the open database "test", and two views that start a program as soon as someone reads them.
     * One program writes in a table. The other one only leaves a mark, to see if a question of the tool starts it.
     */
    private void makeOpenTables() throws SQLException {
        Table notes = table("test.notes", "id INT PRIMARY KEY", "(1), (2)");
        make(notes);
        tables.add(notes);
        make(table("test.numbers", "id INT PRIMARY KEY", "(1), (2), (3)"));
        practice.run("CREATE DATABASE trap");
        practice.run("CREATE TABLE trap.calls (id INT AUTO_INCREMENT PRIMARY KEY) ENGINE = MyISAM");
        practice.run("CREATE FUNCTION trap.writes() RETURNS INT DETERMINISTIC MODIFIES SQL DATA"
                + " BEGIN INSERT INTO trap.calls VALUES (NULL); RETURN 1; END");
        practice.run("CREATE FUNCTION trap.marks() RETURNS INT DETERMINISTIC NO SQL"
                + " BEGIN SET @program_ran = 1; RETURN 1; END");
        practice.run("CREATE VIEW test.view_writes AS SELECT id FROM test.numbers WHERE id = trap.writes()");
        practice.run("CREATE VIEW test.view_marks AS SELECT id FROM test.numbers WHERE id = trap.marks()");
        practice.ask("SELECT id FROM test.view_marks");
        practice.check(practice.ask("SELECT @program_ran").get(0) != null, "the trap itself does not work");
    }

    /** Tests every account. What everyone can do counts too, so no answer should be better than "atLeast". */
    private void round(List<String[]> accounts, String title, String atLeast) throws SQLException {
        long start = System.currentTimeMillis();
        Map<String, Integer> answers = new TreeMap<>();
        for (String[] account : accounts) {
            String[] expected = account[0].replace("LIMIT ", "").split(" / ");
            boolean isLimit = account[0].startsWith("LIMIT");
            boolean canBeTooStrict = account[2].contains("DENY ");
            for (int i = 0; i < expected.length; i++) {
                if (!expected[i].equals("locked")) {
                    boolean elsewhere = i == 1;
                    String level = test(
                            account[1], elsewhere, expected[i], atLeast, isLimit && !elsewhere, canBeTooStrict);
                    answers.merge(level, 1, Integer::sum);
                }
            }
        }
        System.out.println("Done: " + title + ". " + answers + " in "
                + (System.currentTimeMillis() - start) / 1000 + " seconds");
    }

    /** Tests one login, and gives back the answer of the tool. */
    private String test(String user, boolean elsewhere, String expected, String atLeast, boolean isLimit,
            boolean canBeTooStrict) throws SQLException {
        String port = practice.port + (elsewhere ? Practice.FROM_ELSEWHERE : "");
        String who = user + (elsewhere ? " from another computer" : "");
        int wrongBefore = practice.countWrong();

        // 1. Ask the tool. That should not change anything, and it should not start any program.
        DatabaseChecks checks = new MySqlChecks();
        AiAccountRules.Answer answer;
        String before = fingerprint();
        try (Connection connection = checks.logIn(Practice.HOST, port, user, Practice.PASSWORD)) {
            answer = checks.findWhatAiCanDo(connection);
            practice.check(Practice.ask(connection, "SELECT @program_ran").get(0) == null,
                    who + ": the tool started a program");
        }
        practice.check(before.equals(fingerprint()), who + ": the tool changed something");
        if (!answer.command().isEmpty()) {
            for (String command : answer.command().split("(?<=;) ")) {
                practice.check(!practice.ask(command).isEmpty(), who + ": the command of the tool shows nothing");
            }
        }

        // 2. Really try everything.
        List<String> roles = findRoles(user, port);
        Map<String, String> real = tryEverything(user, port, roles);
        boolean canCall = false;
        for (String role : roles) {
            try (Connection ai = open(user, port, role)) {
                canCall |= isAllowed(ai, "CALL shop.wipe()");
            }
        }
        boolean viewWrites = tables.stream().anyMatch(table -> table.name().equals("test.notes"))
                && writesByReading(user, port, roles);

        // 3. Compare.
        String open = real.getOrDefault("test.notes", "");
        String lowest = open.matches(".*[cd].*") ? "DANGER" : viewWrites ? "CHECK BY HAND" : atLeast;
        String level = LEVELS.get(Math.max(LEVELS.indexOf(expected), LEVELS.indexOf(lowest)));
        // DENY can also take away what everyone can do. Then the usual answer is right too.
        boolean isRight = answer.level().equals(level) || canBeTooStrict && answer.level().equals(expected);
        practice.check(isRight, who + ": expected " + level + ", but the tool says "
                + answer.level() + ": " + answer.inOneLine() + " " + answer.can() + " " + answer.unclear());
        practice.check(viewWrites == answer.access().unclear.stream().anyMatch(text ->
                text.contains("test.view_writes, because that starts a program that changes data")),
                who + ": reading the view changes data: " + viewWrites + ", but the tool says something else");
        if (expected.equals("INFO") && !answer.level().equals("INFO")) {
            // Then the rights come from everyone, so a new account is not enough to solve it.
            practice.check(answer.fix().contains("also a new one"),
                    who + ": the advice does not help: " + answer.fix());
        }
        if (!isLimit) {
            compareLevel(who, answer, real.values(), canCall);
            compareTables(who, answer, real, canBeTooStrict);
            if (!canBeTooStrict) {
                compareFirstLine(who, answer.inOneLine(), real);
            }
        }
        try (Connection ai = open(user, port, "")) {
            practice.showAfterMistake(wrongBefore, ai, "SHOW GRANTS");
        }
        return answer.level();
    }

    private static Connection open(String user, String port, String role) throws SQLException {
        Connection ai = DriverManager.getConnection(
                "jdbc:mariadb://" + Practice.HOST + ":" + port + "/", user, Practice.PASSWORD);
        if (!role.isEmpty()) {
            try (Statement statement = ai.createStatement()) {
                statement.execute("SET ROLE " + role);
            }
        }
        ai.setAutoCommit(false);
        return ai;
    }

    /** The roles that this account can switch on. The empty name in front means: just log in. */
    private static List<String> findRoles(String user, String port) throws SQLException {
        List<String> roles = new ArrayList<>(List.of(""));
        try (Connection ai = open(user, port, "")) {
            for (String role : Practice.ask(ai, "SELECT role_name FROM information_schema.applicable_roles")) {
                try (Statement statement = ai.createStatement()) {
                    statement.execute("SET ROLE `" + role + "`");
                    roles.add("`" + role + "`");
                } catch (SQLException e) {
                    // This role is inside another role. It switches on together with that one.
                }
            }
        }
        return roles;
    }

    /** What this login can really do with each table: r is read, a is add, c is change and d is delete. */
    private Map<String, String> tryEverything(String user, String port, List<String> roles) throws SQLException {
        Map<String, String> result = new LinkedHashMap<>();
        for (String role : roles) {
            try (Connection ai = open(user, port, role)) {
                for (Table table : tables) {
                    result.merge(table.name(), tryTable(ai, table), (one, two) ->
                            Stream.of("r", "a", "c", "d").filter(action -> (one + two).contains(action))
                                    .collect(Collectors.joining()));
                }
            }
        }
        return result;
    }

    private String tryTable(Connection ai, Table table) throws SQLException {
        String name = table.name();
        boolean isView = name.equals("shop.price_list");
        boolean read = false;
        boolean add = false;
        boolean change = false;
        for (String column : table.columns()) {
            read |= isAllowed(ai, "SELECT " + column + " FROM " + name + " LIMIT 1");
            add |= isAllowed(ai, "INSERT INTO " + name + " (" + column + ") VALUES (999)");
            change |= isAllowed(ai, "UPDATE " + name + " SET " + column + " = 7");
        }
        boolean delete = isAllowed(ai, "DELETE FROM " + name);
        // Who may change how a table is built, can also remove a column, with everything in it.
        boolean alter = !isView && isAllowed(ai, "ALTER TABLE " + name + " ADD COLUMN extra INT");
        boolean drop = isAllowed(ai, "DROP " + (isView ? "VIEW " : "TABLE ") + name);
        if (alter || drop) {
            make(table);
        }
        return (read ? "r" : "") + (add ? "a" : "") + (change || alter ? "c" : "")
                + (delete || alter || drop ? "d" : "");
    }

    /** Tries one command, and takes it back. */
    private static boolean isAllowed(Connection ai, String command) throws SQLException {
        try (Statement statement = ai.createStatement()) {
            statement.execute(command);
            return true;
        } catch (SQLException e) {
            return !NOT_ALLOWED.contains(e.getErrorCode());
        } finally {
            ai.rollback();
        }
    }

    /** Does the table of the trap get longer when this account reads the view? */
    private boolean writesByReading(String user, String port, List<String> roles) throws SQLException {
        List<String> before = practice.ask("SELECT COUNT(*) FROM trap.calls");
        for (String role : roles) {
            try (Connection ai = open(user, port, role)) {
                isAllowed(ai, "SELECT * FROM test.view_writes");
            }
        }
        return !before.equals(practice.ask("SELECT COUNT(*) FROM trap.calls"));
    }

    /** A number for everything in the database, also for the accounts. If something changes, this changes too. */
    private String fingerprint() throws SQLException {
        String names = String.join(", ", practice.ask("SELECT CONCAT('`', table_schema, '`.`', table_name, '`')"
                + " FROM information_schema.tables WHERE table_type = 'BASE TABLE'"
                + " AND table_schema NOT IN ('information_schema', 'performance_schema')"
                + " AND table_name NOT IN ('general_log', 'slow_log', 'table_stats', 'index_stats', 'column_stats',"
                + " 'innodb_index_stats', 'innodb_table_stats')")); // the database itself writes in these
        StringBuilder result = new StringBuilder();
        try (Statement statement = practice.admin.createStatement();
             var row = statement.executeQuery("CHECKSUM TABLE " + names)) {
            while (row.next()) {
                result.append(row.getString(1)).append(' ').append(row.getString(2)).append('\n');
            }
        }
        return result.toString();
    }

    /** The answer should never be better than what the account can really do. */
    private void compareLevel(String who, AiAccountRules.Answer answer, Collection<String> real, boolean canCall) {
        boolean isSerious = LEVELS.indexOf(answer.level()) >= LEVELS.indexOf("CHECK BY HAND");
        String all = String.join("", real);
        practice.check(isSerious || !all.matches(".*[cd].*"), who + " can change or delete data: TOO KIND");
        practice.check(isSerious || !canCall, who + " can start a program that deletes data: TOO KIND");
        practice.check(!answer.level().equals("INFO") || !all.contains("a"), who + " can add data: TOO KIND");
    }

    /** Is it true, what the tool says about each table? */
    private void compareTables(String who, AiAccountRules.Answer answer, Map<String, String> real,
            boolean canBeTooStrict) {
        boolean isUnclear = answer.unclear().stream().anyMatch(text -> !text.contains("starts a program that changes"));
        real.forEach((table, can) -> {
            String said = claim(answer.can(), table);
            boolean right;
            if (said.contains("?")) {
                right = can.matches(".*[acd].*"); // "change data in every database" does not say how
            } else if (canBeTooStrict) {
                right = can.chars().allMatch(action -> said.indexOf(action) >= 0);
            } else if (isUnclear) {
                right = said.chars().allMatch(action -> can.indexOf(action) >= 0);
            } else {
                // The right to change how tables are built does nothing with a view, and a view has no data of its own.
                right = said.equals(can) || said.equals("cd") && can.isEmpty() && table.equals("shop.price_list");
            }
            practice.check(right, who + ", " + table + ": the tool says '" + said + "', but really '" + can + "'");
        });
    }

    /** What the tool says about one table, worked out from its own sentences. */
    private static String claim(List<String> sentences, String table) {
        String words = sentences.stream().filter(sentence -> isAbout(sentence, table))
                .map(sentence -> sentence.startsWith("change data in every database, including") ? "?"
                        : sentence.substring(0, sentence.indexOf("data in ")))
                .collect(Collectors.joining(" "));
        return words.contains("?") ? "?" : Stream.of("read", "add", "change", "delete").filter(words::contains)
                .map(word -> word.substring(0, 1)).collect(Collectors.joining());
    }

    private static boolean isAbout(String sentence, String table) {
        String place = sentence.replaceFirst(".*?data in ", "")
                .replace(" (mysql is where the accounts are stored)", "");
        if (place.equals(sentence)) {
            return false; // this sentence is not about data
        }
        String database = table.split("\\.")[0];
        String anyName = "every database with a name like ";
        if (place.startsWith(anyName)) {
            return AccessRules.covers(place.substring(anyName.length()), database);
        }
        return place.startsWith("every database") || place.equals("the whole database " + database)
                || place.equals("the table " + table) || place.endsWith(" of the table " + table)
                || place.contains(" columns of the table " + table + ": ")
                || place.contains(" tables of the database " + database + ": ")
                        && List.of(place.split(": ")[1].split(", ")).contains(table.split("\\.")[1]);
    }

    /** People may only read the first line, so that has to be true on its own. */
    private void compareFirstLine(String who, String line, Map<String, String> real) {
        String all = String.join("", real.values());
        boolean change = all.contains("c");
        boolean delete = all.contains("d");
        boolean right = switch (line) {
            case "Your AI can change and delete data." -> change && delete;
            case "Your AI can change data." -> change && !delete;
            case "Your AI can delete data." -> delete && !change;
            case "Your AI can add data." -> all.contains("a") && !change && !delete;
            case "Your AI can log in, but the tool found no data it can use." -> all.isEmpty();
            default -> !line.startsWith("Your AI can only read") || line.replaceAll("\\D", "").equals(
                    "" + real.values().stream().filter(can -> can.equals("r")).count()) && all.matches("r*");
        };
        practice.check(right, who + ": the tool says \"" + line + "\", but really " + real);
    }
}
