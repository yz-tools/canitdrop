import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Everything the tool found out about the login of the AI. AiAccountRules turns this into an answer. */
public class AiAccess {

    final String typedUser;     // the name that the person typed
    final String computer;      // the computer that this login came from
    final String user;          // the account that the database used for it
    final String host;          // where that account may log in from

    final Set<String> serverRights = new TreeSet<>();
    final Map<Place, Set<String>> places = new LinkedHashMap<>();
    final Set<String> roles = new LinkedHashSet<>();        // groups of rights that the AI can switch on
    final Set<String> programs = new TreeSet<>();           // small programs that are stored in the database
    final Set<String> unclear = new LinkedHashSet<>();      // other things that this tool cannot judge

    // MariaDB can give rights and roles to everyone at once. It calls that PUBLIC. A new account has them too.
    final Set<String> openForEveryone = new TreeSet<>();    // the databases with such rights, or * for the whole server
    final Set<String> rolesOfEveryone = new TreeSet<>();

    // MySQL has a setting for that. It gives these roles to every account, also to a new one.
    String mandatoryRoles = "";

    // The tables that the AI can see now. The ones of the database program itself are left out.
    final Set<Place> tables = new TreeSet<>(Comparator.comparing(Place::database).thenComparing(Place::table));

    AiAccess(String typedUser, String computer, String user, String host) {
        this.typedUser = typedUser;
        this.computer = computer;
        this.user = user;
        this.host = host;
    }

    void add(Place place, Set<String> rights) {
        places.computeIfAbsent(place, key -> new TreeSet<>()).addAll(rights);
    }

    /** Is this right on the account's own list, for this place or for everything around it? */
    boolean isListed(String right, Place place) {
        return serverRights.contains(right) || places.entrySet().stream().anyMatch(entry ->
                entry.getKey().listed() && entry.getValue().contains(right) && entry.getKey().covers(place));
    }

    /** Does the account's own list have at least one of these rights for this place, or for a part of it? */
    boolean isMentioned(Set<String> rights, Place place) {
        return rights.stream().anyMatch(right -> isListed(right, place))
                || places.entrySet().stream().anyMatch(entry -> entry.getKey().listed()
                        && place.covers(entry.getKey()) && entry.getValue().stream().anyMatch(rights::contains));
    }
}
