package org.opengacha.engine.run;

import java.util.HashMap;
import java.util.Map;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.engine.PityState;

/** A player's pity state in each pity pool. Immutable; a pool not present is empty. */
public record PityStates(Map<PityPoolId, PityState> pools) {

    public static final PityStates EMPTY = new PityStates(Map.of());

    public PityStates {
        Map<PityPoolId, PityState> copy = new HashMap<>(pools);
        copy.values().removeIf(state -> state.equals(PityState.EMPTY));
        pools = Map.copyOf(copy);
    }

    public PityState get(PityPoolId pool) {
        return pools.getOrDefault(pool, PityState.EMPTY);
    }

    public PityStates with(PityPoolId pool, PityState state) {
        Map<PityPoolId, PityState> copy = new HashMap<>(pools);
        copy.put(pool, state);
        return new PityStates(copy);
    }
}
