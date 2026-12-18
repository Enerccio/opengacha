package org.opengacha.engine.table;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PoolId;

/** A named set of items to pick from, each with a weight. Usually all weights are 1. */
public record Pool(PoolId id, List<PoolEntry> entries) {

    public Pool {
        Objects.requireNonNull(id, "id");
        entries = List.copyOf(entries);
        if (entries.isEmpty()) {
            throw new IllegalArgumentException("Pool " + id + " has no items");
        }
        Set<ItemId> seen = new HashSet<>();
        long total = 0;
        for (PoolEntry entry : entries) {
            if (!seen.add(entry.item())) {
                throw new IllegalArgumentException("Pool " + id + " lists " + entry.item() + " more than once");
            }
            total += entry.weight();
        }
        if (total > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Total weight of pool " + id + " is too large: " + total);
        }
    }

    public static Pool of(PoolId id, PoolEntry... entries) {
        return new Pool(id, List.of(entries));
    }

    public boolean contains(ItemId item) {
        return entries.stream().anyMatch(entry -> entry.item().equals(item));
    }

    /** The entries that are not in {@code excluded}, in pool order. */
    public List<PoolEntry> without(Set<ItemId> excluded) {
        if (excluded.isEmpty()) {
            return entries;
        }
        return entries.stream().filter(entry -> !excluded.contains(entry.item())).toList();
    }
}
