package org.opengacha.engine;

import java.util.Objects;

/** The result of one pull and the pity state after it. */
public record PullOutcome(RollResult result, PityState state) {

    public PullOutcome {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(state, "state");
    }
}
