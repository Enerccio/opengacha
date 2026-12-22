package org.opengacha.config;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.yaml.Location;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What the game's chests and world drops contain, and what happens to those nobody picks up (design §11.1, §11.2). */
public record DropTypesDef(int version, List<DropType> types, Location location) implements VersionedDocument {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** What happens to a drop its player walks away from. */
    public enum OnAbandon {
        /** Granted as if it had been picked up. */
        AUTO_COLLECT,
        /** Sent to the player's inbox. */
        MAIL,
        /** Kept until it is picked up. */
        PERSIST,
        /** Lost, on purpose, and logged. */
        EXPIRE
    }

    /** One possible content; its chance is its weight over the sum of all weights. */
    public record Loot(int weight, List<RewardLineDef> rewards) {
        public Loot {
            rewards = List.copyOf(rewards);
        }
    }

    /**
     * @param abandonAfter how long an untouched drop waits before it counts as abandoned; null for
     *     {@code PERSIST}
     * @param playerClaim whether the player's client may pick it up itself; otherwise only a game
     *     service can, after checking that the player is near
     * @param loot what is rolled when it opens; empty if the game service says what is inside
     * @param mail the text of the mail, for {@code MAIL}
     */
    public record DropType(String id, OnAbandon onAbandon, @Nullable Duration abandonAfter, boolean playerClaim, List<Loot> loot,
            CampaignDef.@Nullable Mail mail) {
        public DropType {
            loot = List.copyOf(loot);
        }

        public int totalWeight() {
            return loot.stream().mapToInt(Loot::weight).sum();
        }
    }

    public DropTypesDef {
        types = types.stream().sorted(Comparator.comparing(DropType::id)).toList();
    }

    public Optional<DropType> type(String id) {
        return types.stream().filter(type -> type.id().equals(id)).findFirst();
    }

    @Override
    public Kind kind() {
        return Kind.DROP_TYPES;
    }

    @Override
    public String canonical() {
        List<Object> list = new ArrayList<>();
        for (DropType type : types) {
            TreeMap<String, Object> json = new TreeMap<>();
            json.put("id", type.id());
            json.put("on_abandon", type.onAbandon().name().toLowerCase(Locale.ROOT));
            if (type.abandonAfter() != null) {
                json.put("abandon_after_seconds", type.abandonAfter().toSeconds());
            }
            json.put("player_claim", type.playerClaim());
            json.put("loot", type.loot().stream().map(loot -> new TreeMap<>(java.util.Map.of("weight", loot.weight(),
                    "rewards", RewardLineDef.json(loot.rewards())))).toList());
            if (type.mail() != null) {
                json.put("title", type.mail().title());
                json.put("body", type.mail().body());
            }
            list.add(json);
        }
        return JSON.writeValueAsString(java.util.Map.of("types", list));
    }

    /** Reads {@link #canonical()} back. */
    public static DropTypesDef parse(int version, String canonical) {
        List<DropType> types = new ArrayList<>();
        for (JsonNode json : JSON.readTree(canonical).get("types").values()) {
            types.add(new DropType(json.get("id").asString(), OnAbandon.valueOf(json.get("on_abandon").asString().toUpperCase(Locale.ROOT)),
                    json.has("abandon_after_seconds") ? Duration.ofSeconds(json.get("abandon_after_seconds").asLong()) : null,
                    json.get("player_claim").asBoolean(),
                    json.get("loot").valueStream().map(loot -> new Loot(loot.get("weight").asInt(), RewardLineDef.parse(loot.get("rewards")))).toList(),
                    json.has("title") ? new CampaignDef.Mail(json.get("title").asString(), json.get("body").asString()) : null));
        }
        return new DropTypesDef(version, types, Location.NONE);
    }
}
