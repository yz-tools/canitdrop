import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds out what an AI may do, with the AI's own login. It needs no admin login.
 * It only looks, and never runs a command that could change something. Always give it a read only connection.
 * That is a second lock, and it also shows which views change data.
 */
public class MySqlAiCheck {

    // The database gives one of these error numbers when it says "you may not do this".
    private static final Set<Integer> NOT_ALLOWED = Set.of(1044, 1142, 1143, 1227, 1370);

    // And this one when a command would change data, while the connection is read only.
    private static final int WOULD_CHANGE_DATA = 1792;

    // Someone can only see a table or a program with at least one of these rights on it.
    private static final Set<String> TABLE_RIGHTS = Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "DROP", "ALTER",
            "CREATE", "INDEX", "REFERENCES", "TRIGGER", "CREATE VIEW", "SHOW VIEW", "DELETE HISTORY", "GRANT OPTION");
    private static final Set<String> PROGRAM_RIGHTS = Set.of(
            "EXECUTE", "CREATE ROUTINE", "ALTER ROUTINE", "SHOW CREATE ROUTINE", "SHOW_ROUTINE");

    // These two hold facts about the database itself, and none of your data.
    private static final String NOT_BUILT_IN =
            " WHERE table_schema NOT IN ('information_schema', 'performance_schema')";

    // These two are also part of the database program. An AI should not need them.
    private static final Set<String> NOT_FOR_AI = Set.of("mysql", "sys");

    /** What to do with each row of an answer. */
    interface RowReader {
        void read(ResultSet row) throws SQLException;
    }

    static AiAccess readAccess(Connection connection) throws SQLException {
        // The first name is the one that was typed, the second is the account that the database used for it.
        List<String> names = new ArrayList<>();
        ask(connection, "SELECT USER(), CURRENT_USER()",
                row -> names.addAll(List.of(row.getString(1), row.getString(2))));
        AiAccess access = new AiAccess(
                userOf(names.get(0)), hostOf(names.get(0)), userOf(names.get(1)), hostOf(names.get(1)));
        access.mandatoryRoles = readMandatoryRoles(connection);
        addRights(connection, access);

        // A role is a group of rights that the AI can switch on by itself, so the tool tries every role.
        // This only counts for the tool's own connection.
        for (String role : List.copyOf(access.roles)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET ROLE " + role);
            } catch (SQLException e) {
                access.unclear.add("what the role " + role + " allows");
                continue;
            }
            addRights(connection, access);
        }
        return access;
    }

    /** MySQL 8 has a setting with roles that every account gets. Returns "" if there are none. */
    static String readMandatoryRoles(Connection connection) {
        StringBuilder roles = new StringBuilder();
        try {
            ask(connection, "SELECT @@mandatory_roles", row -> roles.append(row.getString(1)));
        } catch (SQLException e) {
            // MariaDB and older versions of MySQL do not have this setting.
        }
        return roles.toString();
    }

    /** Adds everything this login may do at this moment. */
    private static void addRights(Connection connection, AiAccess access) throws SQLException {
        List<Place> tables = new ArrayList<>();
        List<Place> views = new ArrayList<>();
        ask(connection, "SELECT table_schema, table_name, table_type FROM information_schema.tables" + NOT_BUILT_IN,
                row -> {
                    Place table = new Place(row.getString(1), row.getString(2), null, false);
                    tables.add(table);
                    if ("VIEW".equals(row.getString(3))) {
                        views.add(table);
                    }
                });

        // 1. The account's own list of rights.
        ask(connection, "SHOW GRANTS", row -> GrantLine.addTo(access, row.getString(1), tables));

        // 2. That list is not always complete. The database can add rights from somewhere else, for example for
        //    a database that is open to every account. So ask for every table what is really allowed.
        Map<Place, String> columns = new HashMap<>();
        ask(connection, "SELECT table_schema, table_name, MIN(column_name) FROM information_schema.columns"
                + NOT_BUILT_IN + " GROUP BY table_schema, table_name",
                row -> columns.put(new Place(row.getString(1), row.getString(2), null, false), row.getString(3)));
        for (Place table : tables) {
            if (!NOT_FOR_AI.contains(table.database().toLowerCase())) {
                access.tables.add(table);
            }
            String name = quoteTable(table);
            addIfAllowed(connection, access, table, "SELECT", "SELECT 1 FROM " + name);
            addIfAllowed(connection, access, table, "INSERT", "INSERT INTO " + name + " () VALUES ()");
            addIfAllowed(connection, access, table, "DELETE", "DELETE FROM " + name);
            // This question needs the name of a column, and the database does not show one for every table.
            // Then any name will do, because the database looks at the rights before it looks for the column.
            addIfAllowed(connection, access, table, "UPDATE",
                    "UPDATE " + name + " SET " + quote(columns.getOrDefault(table, "id")) + " = NULL");
            // The AI sees this table, but nothing explains why. Then it has a right that this tool cannot see.
            if (!access.isMentioned(TABLE_RIGHTS, table)) {
                access.add(table, Set.of());
            }
        }

        // 3. A view is a saved question. Reading it can start a hidden program, and that program can change data.
        //    On a read only connection the database refuses such a view, so that shows which ones do this.
        for (Place view : views) {
            if (getReady(connection, "SELECT 1 FROM " + quoteTable(view)) == WOULD_CHANGE_DATA) {
                access.tables.remove(view); // so the tool never offers it for a safe account
                access.unclear.add("what happens when it reads " + view.fullName()
                        + ", because that starts a program that changes data");
            }
        }

        // 4. Programs that are stored in the database. Who can read mysql.proc sees them all, so that says nothing.
        //    INVOKER means: this program runs with the AI's own rights, so it cannot do more than the AI itself.
        //    MySQL has many of those built in, and everyone sees them.
        if (!access.isListed("SELECT", new Place("mysql", "proc", null, false))) {
            ask(connection, "SELECT routine_schema, routine_name FROM information_schema.routines"
                    + " WHERE security_type <> 'INVOKER'", row -> {
                if (!access.isMentioned(PROGRAM_RIGHTS, new Place(row.getString(1), null, null, false))) {
                    access.programs.add(GrantLine.programName(row.getString(1), row.getString(2)));
                }
            });
        }
    }

    /** Adds a right that is not on the account's own list, if the database would allow the command. */
    private static void addIfAllowed(Connection connection, AiAccess access, Place table, String right,
            String command) {
        // The database can also refuse because this connection is read only. Then the right is there, so it counts.
        if (!access.isMentioned(Set.of(right), table) && !NOT_ALLOWED.contains(getReady(connection, command))) {
            access.add(table, Set.of(right));
        }
    }

    /**
     * PREPARE makes the database get a command ready, without running it. For that it looks at the rights first.
     * Returns the number of the error, or 0 if there was none.
     * (EXPLAIN is not safe enough here: it can start a program that is hidden in a view.)
     */
    private static int getReady(Connection connection, String command) {
        try (PreparedStatement statement = connection.prepareStatement("PREPARE question FROM ?")) {
            statement.setString(1, command);
            statement.execute();
            return 0;
        } catch (SQLException e) {
            return e.getErrorCode();
        }
    }

    static void ask(Connection connection, String question, RowReader reader) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(question)) {
            while (row.next()) {
                reader.read(row);
            }
        }
    }

    /** The database writes an account as user@host. The host cannot hold an @. */
    private static String userOf(String account) {
        return account.substring(0, account.lastIndexOf('@'));
    }

    private static String hostOf(String account) {
        return account.substring(account.lastIndexOf('@') + 1);
    }

    /** The name of a table, safe to use in a command. For example: `shop`.`orders` */
    static String quoteTable(Place table) {
        return quote(table.database()) + "." + quote(table.table());
    }

    private static String quote(String name) {
        return "`" + name.replace("`", "``") + "`";
    }
}
