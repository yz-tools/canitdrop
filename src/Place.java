/**
 * One place where an account has rights. Without a table it is a whole database, and without a column
 * it is a whole table. "Listed" means that these rights are on the account's own list of rights.
 */
public record Place(String database, String table, String column, boolean listed) {

    boolean isWholeDatabase() {
        return table == null;
    }

    /** The table that this column is in. */
    Place wholeTable() {
        return new Place(database, table, null, listed);
    }

    /** Is the other place the same as this one, or a part of it? */
    boolean covers(Place other) {
        if (isWholeDatabase()) {
            return AccessRules.covers(database, other.database);
        }
        return database.equalsIgnoreCase(other.database) && table.equalsIgnoreCase(other.table)
                && (column == null || column.equalsIgnoreCase(other.column));
    }

    /** The built-in mysql database is where the accounts and their scrambled passwords are stored. */
    boolean holdsAccounts() {
        return AccessRules.covers(database, "mysql");
    }

    /** For example: shop.orders, or only shop for a whole database. */
    String fullName() {
        return isWholeDatabase() ? database : database + "." + table;
    }

    /** Its own name, without the name of the database or table it is in. */
    String name() {
        return column != null ? column : table != null ? table : database;
    }

    /** For example: " tables of the database shop". Places with the same surroundings can share a line. */
    String surroundings() {
        String note = database.equalsIgnoreCase("mysql") ? " (mysql is where the accounts are stored)" : "";
        return column != null ? " columns of the table " + database + "." + table + note
                : table != null ? " tables of the database " + database + note : " database " + database;
    }

    /** For example: the table shop.orders */
    String inWords() {
        String note = database.equalsIgnoreCase("mysql") ? " (mysql is where the accounts are stored)" : "";
        if (column != null) {
            return "the column " + column + " of the table " + database + "." + table + note;
        }
        if (table != null) {
            return "the table " + database + "." + table + note;
        }
        // In a permission, % means any text. \% and \_ are a normal % and _ in the name.
        if (database.equals("%")) {
            return "every database";
        }
        String name = database.replace("\\_", "_").replace("\\%", "%");
        if (database.replace("\\%", "").contains("%")) {
            return "every database with a name like " + name;
        }
        return "the whole database " + name + note;
    }
}
