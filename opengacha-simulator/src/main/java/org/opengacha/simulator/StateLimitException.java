package org.opengacha.simulator;

/** A rate table's pity chain would have more states than the configured limit allows. */
public final class StateLimitException extends RuntimeException {

    private final StateBound bound;
    private final long limit;

    public StateLimitException(StateBound bound, long limit) {
        super("rate table " + bound.table() + " has up to " + (bound.states() == Long.MAX_VALUE ? "too many" : bound.states())
                + " pity states (" + bound.describe() + "), over the limit of " + limit
                + " for exact rates. Reduce the counters' ranges, or set long_run_rates: simulated to disclose simulated rates instead");
        this.bound = bound;
        this.limit = limit;
    }

    public StateBound bound() {
        return bound;
    }

    public long limit() {
        return limit;
    }
}
