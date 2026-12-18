package org.opengacha.config;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.opengacha.config.yaml.Location;

/**
 * A source of grants outside gameplay, such as promo codes, admin grants, mail or a game service
 * (design §11.4), and the policy that limits what it may grant.
 *
 * <p>Subjects are currency IDs or {@code item:<pattern>}, where the pattern is an item ID, a
 * prefix ending in {@code *}, or {@code *} for every item. Limits are keyed by subject too, and
 * count the currency amount or the item copies that match.
 *
 * @param id {@code <type>} or {@code <type>:<name>}; the type is one of {@link #TYPES}
 * @param allowed what the source may grant; anything else is refused. Paid currency is never
 *     granted by a source: what it grants is always free.
 * @param maxPerGrant the most one grant may contain
 * @param maxPerPlayerPerDay the most one player may receive from this source in 24 hours
 * @param approvalAbove above this, a grant needs a second person's approval
 * @param requires request fields that must be filled in: {@code reason}, {@code ticket_ref}
 */
public record GrantSourceDef(
        String id,
        List<String> allowed,
        Map<String, Long> maxPerGrant,
        Map<String, Long> maxPerPlayerPerDay,
        Map<String, Long> approvalAbove,
        Set<String> requires,
        Location location) {

    public static final List<String> TYPES = List.of("event", "login", "promo_code", "admin_grant", "mail", "service");
    public static final Set<String> REQUIRABLE = Set.of("reason", "ticket_ref");
    public static final Pattern ID = Pattern.compile("^(" + String.join("|", TYPES) + ")(:[a-z0-9][a-z0-9_-]{0,62})?$");
    public static final Pattern SUBJECT = Pattern.compile("^([a-z][a-z0-9_]{0,63}|item:(\\*|[a-z][a-z0-9_]{0,63}\\*?))$");

    public GrantSourceDef {
        allowed = List.copyOf(allowed);
        maxPerGrant = Map.copyOf(maxPerGrant);
        maxPerPlayerPerDay = Map.copyOf(maxPerPlayerPerDay);
        approvalAbove = Map.copyOf(approvalAbove);
        requires = Set.copyOf(requires);
    }

    public String type() {
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(0, colon);
    }

    /** The canonical form of the policy, stored with every change of it. */
    public String canonical() {
        return "{\"allowed\":" + allowed.stream().sorted().map(s -> "\"" + s + "\"").collect(Collectors.joining(",", "[", "]"))
                + ",\"max_per_grant\":" + limits(maxPerGrant)
                + ",\"max_per_player_per_day\":" + limits(maxPerPlayerPerDay)
                + ",\"approval_above\":" + limits(approvalAbove)
                + ",\"requires\":" + requires.stream().sorted().map(s -> "\"" + s + "\"").collect(Collectors.joining(",", "[", "]"))
                + "}";
    }

    private static String limits(Map<String, Long> limits) {
        return new TreeMap<>(limits).entrySet().stream()
                .map(e -> "\"" + e.getKey() + "\":" + e.getValue())
                .collect(Collectors.joining(",", "{", "}"));
    }
}
