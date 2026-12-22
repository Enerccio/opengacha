package org.opengacha.config;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.PlayerId;
import org.opengacha.config.yaml.Location;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Rewards offered to many players at once (design §11.7, §11.9): a mail campaign, claimed from the
 * inbox, or a promo campaign, claimed with a code. A campaign has no versions: once it is
 * published it never changes, and a correction is a new campaign.
 *
 * @param source the grant source whose policy limits it
 * @param rewards what each claim gives; a mail campaign without any is an announcement
 * @param from when claiming starts; null for as soon as it is published
 * @param until when claiming ends
 * @param mail the text, for mail campaigns
 * @param promo the codes, for promo campaigns
 */
public record CampaignDef(Kind kind, String id, String source, List<RewardLineDef> rewards, @Nullable Instant from, Instant until,
        Eligibility eligibility, @Nullable Mail mail, @Nullable Promo promo, @Nullable String reason, @Nullable String incidentRef,
        Location location) {

    /** Starts with a letter and has no colon, so it is never confused with the ID of a single mail. */
    public static final Pattern ID = Pattern.compile("[a-z][a-z0-9_-]{0,63}");

    /** A code as stored and compared: see {@link #normalized}. */
    public static final Pattern CODE = Pattern.compile("[A-Z0-9]{4,32}");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public enum Kind {
        MAIL("mail campaign", "mail"),
        PROMO_CODE("promo campaign", "promo_code");

        private final String label;
        private final String source;

        Kind(String label, String source) {
            this.label = label;
            this.source = source;
        }

        public String label() {
            return label;
        }

        /** The type of the grant sources it may use, and the default source. */
        public String source() {
            return source;
        }
    }

    /**
     * Who may claim; an empty list or null does not limit. It is evaluated when a player claims.
     *
     * @param regions region codes
     * @param accountClasses {@code PLAYER}, {@code TESTER}, {@code STREAMER}, {@code STAFF}
     * @param platforms the store platforms the client reports; for promo campaigns
     */
    public record Eligibility(List<String> regions, @Nullable Instant registeredBefore, List<String> accountClasses,
            List<PlayerId> players, List<String> platforms) {

        public static final Eligibility EVERYONE = new Eligibility(List.of(), null, List.of(), List.of(), List.of());

        public Eligibility {
            regions = regions.stream().sorted().toList();
            accountClasses = accountClasses.stream().sorted().toList();
            players = players.stream().sorted(java.util.Comparator.comparingLong(PlayerId::value)).toList();
            platforms = platforms.stream().sorted().toList();
        }
    }

    /** The text of a mail: plain text, or keys the client translates. */
    public record Mail(String title, String body) {}

    /**
     * @param code the one code every player enters, normalized; null if every player gets a code of
     *     their own
     * @param codes how many single-use codes may be generated; 0 for a shared code
     * @param perPlayer how often one player may redeem
     * @param total how often all players together may; null for no limit
     */
    public record Promo(@Nullable String code, int codes, int perPlayer, @Nullable Long total) {
        public boolean shared() {
            return code != null;
        }
    }

    public CampaignDef {
        rewards = List.copyOf(rewards);
    }

    /** Players type codes in any case, with or without dashes and spaces. */
    public static String normalized(String code) {
        return code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
    }

    public String canonical() {
        TreeMap<String, Object> json = new TreeMap<>();
        json.put("source", source);
        json.put("rewards", RewardLineDef.json(rewards));
        put(json, "from", from == null ? null : from.toString());
        json.put("until", until.toString());
        json.put("regions", eligibility.regions());
        put(json, "registered_before", eligibility.registeredBefore() == null ? null : eligibility.registeredBefore().toString());
        json.put("account_classes", eligibility.accountClasses());
        json.put("players", eligibility.players().stream().map(p -> Long.toString(p.value())).toList());
        json.put("platforms", eligibility.platforms());
        if (mail != null) {
            json.put("title", mail.title());
            json.put("body", mail.body());
        }
        if (promo != null) {
            put(json, "code", promo.code());
            json.put("codes", promo.codes());
            json.put("per_player", promo.perPlayer());
            put(json, "total", promo.total());
        }
        put(json, "reason", reason);
        put(json, "incident_ref", incidentRef);
        return JSON.writeValueAsString(json);
    }

    public String contentHash() {
        return ContentHash.sha256(canonical());
    }

    /** Reads {@link #canonical()} back. */
    public static CampaignDef parse(Kind kind, String id, String canonical) {
        JsonNode json = JSON.readTree(canonical);
        Eligibility eligibility = new Eligibility(texts(json, "regions"), instant(json, "registered_before"), texts(json, "account_classes"),
                texts(json, "players").stream().map(p -> new PlayerId(Long.parseLong(p))).toList(), texts(json, "platforms"));
        return new CampaignDef(kind, id, json.get("source").asString(), RewardLineDef.parse(json.get("rewards")), instant(json, "from"),
                Instant.parse(json.get("until").asString()), eligibility,
                kind == Kind.MAIL ? new Mail(json.get("title").asString(), json.get("body").asString()) : null,
                kind == Kind.PROMO_CODE ? new Promo(text(json, "code"), json.get("codes").asInt(), json.get("per_player").asInt(),
                        json.has("total") ? json.get("total").asLong() : null) : null,
                text(json, "reason"), text(json, "incident_ref"), Location.NONE);
    }

    private static void put(TreeMap<String, Object> json, String key, @Nullable Object value) {
        if (value != null) {
            json.put(key, value);
        }
    }

    private static List<String> texts(JsonNode json, String key) {
        return json.get(key).valueStream().map(JsonNode::asString).toList();
    }

    private static @Nullable String text(JsonNode json, String key) {
        return json.has(key) ? json.get(key).asString() : null;
    }

    private static @Nullable Instant instant(JsonNode json, String key) {
        return json.has(key) ? Instant.parse(json.get(key).asString()) : null;
    }
}
