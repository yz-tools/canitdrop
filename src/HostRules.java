/** The rules for check 3: from how many places can an account log in? */
public class HostRules {

    public enum Reach { THIS_COMPUTER, ONE_OTHER_COMPUTER, GROUP, ANYWHERE }

    /** Sorts the "host" part of an account. % means any text and _ means any one letter. */
    static Reach reach(String host) {
        String place = host == null ? "" : host.trim().toLowerCase();

        // Only wildcards, such as % or %.%, means anywhere. So does an empty host.
        if (place.replaceAll("[%_.:]", "").isEmpty()) {
            return Reach.ANYWHERE;
        }
        // 127.something always means the computer the database is on.
        if (place.equals("localhost") || place.equals("::1") || place.matches("127\\.[0-9.%_/]+")) {
            return Reach.THIS_COMPUTER;
        }
        // address/mask is another way to write a group of computers.
        int slash = place.indexOf('/');
        if (slash >= 0) {
            String mask = place.substring(slash + 1);
            if (mask.equals("0") || mask.equals("0.0.0.0")) {
                return Reach.ANYWHERE;
            }
            if (mask.equals("32") || mask.equals("255.255.255.255")) {
                return Reach.ONE_OTHER_COMPUTER;
            }
            return Reach.GROUP;
        }
        if (place.contains("%") || place.contains("_")) {
            return Reach.GROUP;
        }
        return Reach.ONE_OTHER_COMPUTER;
    }

    /** Where an account can log in from, in plain words. */
    static String fromWhere(String host) {
        return switch (reach(host)) {
            case ANYWHERE -> "from any computer";
            case GROUP -> "from a group of computers";
            case ONE_OTHER_COMPUTER -> "from one other computer";
            case THIS_COMPUTER -> "from the same computer as the database";
        };
    }

    /** Who can log in when an account has no password? */
    static String whoCanLogIn(String host) {
        return switch (reach(host)) {
            case ANYWHERE -> "Anyone who can reach this database";
            case GROUP -> "Anyone on one of those computers";
            case ONE_OTHER_COMPUTER -> "Anyone on that computer";
            case THIS_COMPUTER -> "Anyone on the same computer as the database";
        };
    }

    /** Works out from the settings if the database only accepts connections from its own computer. */
    static boolean onlyAcceptsThisComputer(String skipNetworking, String bindAddress) {
        if ("ON".equalsIgnoreCase(skipNetworking)) {
            return true;
        }
        if (bindAddress == null || bindAddress.isBlank()) {
            return false;
        }
        for (String address : bindAddress.split(",")) {
            if (!address.trim().matches("(?i)localhost|::1|127\\.[0-9.]+")) {
                return false;
            }
        }
        return true;
    }

    /** Returns the problem to report for one admin account, or null if it can only log in from this computer. */
    static Finding judge(String account, String user, String host, boolean noPassword, boolean onlyThisComputer) {
        Reach reach = reach(host);
        String level;
        String problem;
        switch (reach) {
            case ANYWHERE -> {
                level = "DANGER";
                problem = "This admin account can log in from any computer.";
            }
            case GROUP -> {
                level = noPassword ? "DANGER" : "WARNING";
                problem = "This admin account can log in from a group of computers: " + host;
            }
            case ONE_OTHER_COMPUTER -> {
                level = noPassword ? "WARNING" : "INFO";
                problem = "This admin account can log in from one named computer: " + host;
            }
            default -> {
                return null;
            }
        }
        if (noPassword) {
            problem += "\nIt also has NO PASSWORD. Fix this one first.";
        }

        String why = noPassword
                ? whoCanLogIn(host) + " could take over without a password."
                : "Someone who steals or guesses the password could take over.";
        if (onlyThisComputer) {
            why += "\nThe risk is lower for now: the database only accepts connections from its own computer.";
        }

        String fix = noPassword ? "Set a strong password (see check 1).\n" : "";
        String command = "";
        if (reach == Reach.ONE_OTHER_COMPUTER) {
            fix += "Check that you know this computer and that it still needs admin access.";
        } else {
            fix += "Find out who or what uses this account, and from which computer. Then allow only that computer.\n"
                    + "For example, this allows only the same computer as the database, and blocks all others:";
            String safeUser = user.replace("\\", "\\\\").replace("'", "''");
            command = "RENAME USER " + account + " TO '" + safeUser + "'@'localhost';";
        }
        return new Finding(level, account, problem, why, fix, command);
    }
}
