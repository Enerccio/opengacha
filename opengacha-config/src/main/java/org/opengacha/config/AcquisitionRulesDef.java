package org.opengacha.config;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.yaml.Location;

/**
 * What an item is worth to the account that receives it (design §8.4): how many copies count,
 * and what a duplicate or a copy beyond the maximum grants instead. Rules are set per rarity, with
 * per-item overrides, and versioned: a change needs a new version.
 *
 * @param byRarity the rule for each rarity
 * @param overrides per-item rules, already merged over the item's rarity rule
 */
public record AcquisitionRulesDef(
        String id, int version, Map<Integer, Rule> byRarity, Map<ItemId, Rule> overrides, Location location) {

    /**
     * One resolved rule.
     *
     * @param maxCopies the most copies an account keeps; null for no limit. A copy beyond it is
     *     never kept: it is converted into {@code onMaxed}.
     * @param onDuplicate granted for a copy that is kept but not the first
     * @param onMaxed granted for a copy beyond {@code maxCopies}
     */
    public record Rule(@Nullable Integer maxCopies, List<CurrencyGrant> onDuplicate, List<CurrencyGrant> onMaxed) {
        public Rule {
            onDuplicate = List.copyOf(onDuplicate);
            onMaxed = List.copyOf(onMaxed);
        }

        public static final Rule UNLIMITED = new Rule(null, List.of(), List.of());

        String canonical() {
            return "{\"max\":" + maxCopies + ",\"dup\":" + grants(onDuplicate) + ",\"maxed\":" + grants(onMaxed) + "}";
        }

        private static String grants(List<CurrencyGrant> grants) {
            return grants.stream()
                    .sorted(java.util.Comparator.comparing(g -> g.currency().value()))
                    .map(g -> "[\"" + g.currency() + "\"," + g.amount() + "]")
                    .collect(Collectors.joining(",", "[", "]"));
        }
    }

    public record CurrencyGrant(CurrencyId currency, long amount) {}

    public AcquisitionRulesDef {
        byRarity = Map.copyOf(byRarity);
        overrides = Map.copyOf(overrides);
    }

    /** The rule for an item: its override, else its rarity's rule. */
    public Optional<Rule> ruleFor(ItemId item, int rarity) {
        Rule override = overrides.get(item);
        return override != null ? Optional.of(override) : Optional.ofNullable(byRarity.get(rarity));
    }

    /** The canonical form: what the content hash covers. */
    public String canonical() {
        Map<String, String> parts = new TreeMap<>();
        byRarity.forEach((rarity, rule) -> parts.put("rarity:" + String.format("%04d", rarity), rule.canonical()));
        overrides.forEach((item, rule) -> parts.put("item:" + item, rule.canonical()));
        return parts.entrySet().stream()
                .map(e -> "\"" + e.getKey() + "\":" + e.getValue())
                .collect(Collectors.joining(",", "{", "}"));
    }

    public String contentHash() {
        return ContentHash.sha256(canonical());
    }
}
