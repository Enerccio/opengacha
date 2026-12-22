package org.opengacha.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import tools.jackson.databind.JsonNode;

/**
 * One reward of a campaign or a drop: an amount of a currency, or copies of an item. Exactly one
 * of {@code currency} and {@code item} is set.
 */
public record RewardLineDef(@Nullable CurrencyId currency, @Nullable ItemId item, long amount) {

    /** The most copies of one item a line may give. */
    public static final int MAX_COPIES = 1_000;

    public RewardLineDef {
        if ((currency == null) == (item == null)) {
            throw new IllegalArgumentException("a reward is either a currency or an item");
        }
        if (amount < 1 || item != null && amount > MAX_COPIES) {
            throw new IllegalArgumentException(item == null ? "an amount must be positive" : "1 to " + MAX_COPIES + " copies of an item");
        }
    }

    /** A form {@link #parse} reads back, for canonical JSON. */
    public static List<Map<String, Object>> json(List<RewardLineDef> lines) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (RewardLineDef line : lines) {
            list.add(new java.util.TreeMap<>(line.currency() != null
                    ? Map.of("currency", line.currency().value(), "amount", line.amount())
                    : Map.of("item", java.util.Objects.requireNonNull(line.item()).value(), "amount", line.amount())));
        }
        return list;
    }

    public static List<RewardLineDef> parse(JsonNode lines) {
        return lines.valueStream().map(node -> new RewardLineDef(
                node.has("currency") ? new CurrencyId(node.get("currency").asString()) : null,
                node.has("item") ? new ItemId(node.get("item").asString()) : null,
                node.get("amount").asLong())).toList();
    }

    @Override
    public String toString() {
        return amount + (currency != null ? " " + currency : " × " + item);
    }
}
