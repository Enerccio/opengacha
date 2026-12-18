package org.opengacha.engine.rules;

import java.util.List;

/**
 * What a rule set produced for one event: grants, and secondary rolls to run, both in rule order.
 */
public record Evaluation(List<Grant> grants, List<SecondaryRoll> rolls) {

    public static final Evaluation NONE = new Evaluation(List.of(), List.of());

    public Evaluation {
        grants = List.copyOf(grants);
        rolls = List.copyOf(rolls);
    }

    /** A secondary roll a rule asked for. */
    public record SecondaryRoll(Action.Roll roll, RuleRef source) {}
}
