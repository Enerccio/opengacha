package org.opengacha.engine;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.opengacha.common.id.CounterKey;

/**
 * A player's counters in one pity pool. Immutable. A counter that is not present reads as 0, and
 * counters at 0 are not stored, so two states with the same values are equal.
 *
 * <p>Counters the rate table doesn't use pass through a pull unchanged, because a pity pool can be
 * shared by several tables.
 */
public record PityState(Map<CounterKey, Integer> values) {

    public static final PityState EMPTY = new PityState(Map.of());

    public PityState {
        Map<CounterKey, Integer> sorted = new LinkedHashMap<>();
        values.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().value()))
                .forEach(entry -> {
                    int value = Objects.requireNonNull(entry.getValue(), "counter value");
                    if (value < 0) {
                        throw new IllegalArgumentException(
                                "Counter " + entry.getKey() + " must not be negative, got: " + value);
                    }
                    if (value > 0) {
                        sorted.put(entry.getKey(), value);
                    }
                });
        values = java.util.Collections.unmodifiableMap(sorted);
    }

    public int get(CounterKey key) {
        return values.getOrDefault(key, 0);
    }

    /** A copy with one counter set. */
    public PityState with(CounterKey key, int value) {
        Map<CounterKey, Integer> copy = new LinkedHashMap<>(values);
        copy.put(key, value);
        return new PityState(copy);
    }

    @Override
    public String toString() {
        return "PityState" + values;
    }
}
