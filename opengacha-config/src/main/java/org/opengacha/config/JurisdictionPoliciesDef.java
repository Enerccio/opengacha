package org.opengacha.config;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.yaml.Location;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the law of a player's home asks for (design §13.4): price display, minors, and opting out
 * of paid random rewards. Policies decide what players see and what is enforced; everything is
 * always computed.
 */
public record JurisdictionPoliciesDef(int version, List<Policy> policies, Location location) implements VersionedDocument {

    /** The policy of every country no other policy names. */
    public static final String DEFAULT = "DEFAULT";

    /** The policy of the EU's member states that have none of their own. */
    public static final String EU = "EU";

    public static final List<String> EU_COUNTRIES = List.of("AT", "BE", "BG", "CY", "CZ", "DE", "DK", "EE", "ES", "FI", "FR", "GR",
            "HR", "HU", "IE", "IT", "LT", "LU", "LV", "MT", "NL", "PL", "PT", "RO", "SE", "SI", "SK");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public JurisdictionPoliciesDef {
        policies = policies.stream().sorted(Comparator.comparing(Policy::id)).toList();
    }

    /** Whether players are shown real-money estimates. Admins always are. */
    public enum MoneyDisplay {
        /** Shown, and clients must display them. */
        REQUIRED,
        /** Sent to clients, which may display them. */
        OPTIONAL,
        /** Not sent to clients. */
        OFF
    }

    /** How the reference price of one unit of a paid currency is chosen. */
    public enum EstimateMethod {
        /** The highest price per paid unit among packs that are not promotional. */
        NO_DISCOUNT,
        /** The price per paid unit of the smallest pack that is not promotional. */
        SMALLEST_PACK
    }

    /** What a minor may do. */
    public enum MinorRule {
        ALLOWED,
        DISABLED_UNLESS_GUARDIAN_CONSENT,
        DISABLED;

        public boolean allows(boolean guardianConsent) {
            return this == ALLOWED || this == DISABLED_UNLESS_GUARDIAN_CONSENT && guardianConsent;
        }
    }

    /**
     * One jurisdiction's rules.
     *
     * @param id a country code, {@code EU}, {@code DEFAULT}, or a name of your own for {@code countries}
     * @param countries the countries it covers; empty for {@code DEFAULT}
     * @param paidCurrency whether minors may buy paid currency
     * @param paidRandomRewards whether minors may pay for pulls with paid currency
     * @param unknownAgeIsMinor treats players who never declared their age as minors
     * @param optOut whether players can switch paid random rewards off for themselves
     */
    public record Policy(String id, List<String> countries, MoneyDisplay moneyEstimate, EstimateMethod estimateMethod,
            MinorRule paidCurrency, MinorRule paidRandomRewards, boolean unknownAgeIsMinor, boolean optOut) {

        /** In force where nothing is configured: estimates are shown if there are prices, nothing is restricted. */
        public static final Policy NONE = new Policy(DEFAULT, List.of(), MoneyDisplay.OPTIONAL, EstimateMethod.NO_DISCOUNT,
                MinorRule.ALLOWED, MinorRule.ALLOWED, false, true);

        public Policy {
            countries = countries.stream().sorted().toList();
        }
    }

    /** The policy for a country: its own or its group's, else the EU's, else the default. */
    public Policy forCountry(@Nullable String country) {
        Policy eu = null;
        Policy fallback = Policy.NONE;
        for (Policy policy : policies) {
            if (policy.id().equals(DEFAULT)) {
                fallback = policy;
            } else if (country != null && policy.countries().contains(country)) {
                if (!policy.id().equals(EU)) {
                    return policy;
                }
                eu = policy;
            }
        }
        return eu != null ? eu : fallback;
    }

    @Override
    public Kind kind() {
        return Kind.JURISDICTION_POLICIES;
    }

    @Override
    public String canonical() {
        List<Object> list = new ArrayList<>();
        for (Policy policy : policies) {
            list.add(new TreeMap<>(Map.of("id", policy.id(), "countries", policy.countries(),
                    "money_estimate", text(policy.moneyEstimate()), "estimate_method", text(policy.estimateMethod()),
                    "minors_paid_currency", text(policy.paidCurrency()), "minors_paid_random_rewards", text(policy.paidRandomRewards()),
                    "unknown_age_is_minor", policy.unknownAgeIsMinor(), "opt_out", policy.optOut())));
        }
        return JSON.writeValueAsString(Map.of("policies", list));
    }

    /** Reads {@link #canonical()} back. */
    public static JurisdictionPoliciesDef parse(int version, String canonical) {
        List<Policy> policies = new ArrayList<>();
        for (JsonNode node : JSON.readTree(canonical).get("policies").values()) {
            policies.add(new Policy(node.get("id").asString(), node.get("countries").valueStream().map(JsonNode::asString).toList(),
                    value(MoneyDisplay.class, node, "money_estimate"), value(EstimateMethod.class, node, "estimate_method"),
                    value(MinorRule.class, node, "minors_paid_currency"), value(MinorRule.class, node, "minors_paid_random_rewards"),
                    node.get("unknown_age_is_minor").asBoolean(), node.get("opt_out").asBoolean()));
        }
        return new JurisdictionPoliciesDef(version, policies, Location.NONE);
    }

    private static String text(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static <E extends Enum<E>> E value(Class<E> type, JsonNode node, String key) {
        return Enum.valueOf(type, node.get(key).asString().toUpperCase(Locale.ROOT));
    }
}
