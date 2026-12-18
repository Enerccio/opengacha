package org.opengacha.engine.table;

import java.util.Objects;
import org.opengacha.common.id.CounterKey;

/**
 * Forces an outcome after enough misses. The counter counts consecutive misses; once it reaches
 * {@code afterLosses}, the next roll that reaches this point takes the guaranteed outcome, and a
 * hit resets the counter.
 *
 * <p>A 50/50 with a guarantee after one loss is {@code new Guarantee(lost_5050, 1)}.
 */
public record Guarantee(CounterKey counter, int afterLosses) {

    public Guarantee {
        Objects.requireNonNull(counter, "counter");
        if (afterLosses < 1) {
            throw new IllegalArgumentException("A guarantee needs at least one loss, got: " + afterLosses);
        }
    }
}
