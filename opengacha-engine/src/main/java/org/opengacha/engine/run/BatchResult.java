package org.opengacha.engine.run;

import java.util.List;
import java.util.Objects;

/** The result of a batch of pulls, and the pity states after all of them. */
public record BatchResult(List<PullRecord> pulls, PityStates states) {

    public BatchResult {
        pulls = List.copyOf(pulls);
        Objects.requireNonNull(states, "states");
    }
}
