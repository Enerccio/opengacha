package org.opengacha.engine.rules;

import java.util.List;
import java.util.Objects;

/** If {@code when} holds, do every action. */
public record Rule(Condition when, List<Action> actions) {

    public Rule {
        Objects.requireNonNull(when, "when");
        actions = List.copyOf(actions);
        if (actions.isEmpty()) {
            throw new IllegalArgumentException("A rule needs at least one action");
        }
    }

    public static Rule of(Condition when, Action... actions) {
        return new Rule(when, List.of(actions));
    }
}
