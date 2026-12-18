package org.opengacha.engine;

import java.util.Objects;

/** One possible outcome of the next pull: what is rolled, the state after it, and its exact probability. */
public record Transition(RollResult result, PityState state, Fraction probability) {

    public Transition {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(probability, "probability");
    }
}
