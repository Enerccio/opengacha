package org.opengacha.simulator;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.opengacha.engine.table.RateTable;

/**
 * An upper bound on the states of a rate table's pity chain, computed from the table alone: the
 * product of how many values each counter the table reads can take. Building the chain costs memory
 * in proportion to its states, so the bound is checked first: a table whose bound is too large is
 * refused before anything is built.
 *
 * @param table the rate table, as {@code id vN}
 * @param states the bound; {@link Long#MAX_VALUE} if it overflows
 * @param counters each counter with its number of values, largest first
 */
public record StateBound(String table, long states, Map<String, Integer> counters) {

    public StateBound {
        Objects.requireNonNull(table, "table");
        counters = Map.copyOf(counters);
    }

    /** The bound of one table's chain (secondary tables have chains of their own). */
    public static StateBound of(RateTable table) {
        return of(new StateSpace(table), table);
    }

    static StateBound of(StateSpace space, RateTable table) {
        Map<String, Integer> counters = new LinkedHashMap<>();
        space.ranges().forEach((counter, range) -> counters.put(counter.value(), range));
        return new StateBound(table.id().value() + " v" + table.version(), space.bound(), counters);
    }

    static void check(RateTable table, StateSpace space, long maxStates) {
        long bound = space.bound();
        if (bound > maxStates) {
            throw new StateLimitException(of(space, table), maxStates);
        }
    }

    /** The counters that drive the bound, e.g. {@code since_5 × 90, since_4 × 10}. */
    public String describe() {
        StringBuilder out = new StringBuilder();
        counters.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .forEach(entry -> out.append(out.isEmpty() ? "" : " × ").append(entry.getKey()).append(" (")
                        .append(entry.getValue()).append(")"));
        return out.toString();
    }
}
