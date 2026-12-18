package org.opengacha.engine.rules;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.opengacha.common.id.RuleSetId;

/**
 * One version of a pull reward rule set. Immutable; published and frozen like a rate table.
 *
 * <p>Secondary rolls can trigger further rolls only as deep as {@code maxRollDepth} allows: with
 * the default of 1, a secondary roll's own rules may grant, but not roll again. Because rule sets
 * are immutable and built bottom-up, a rule set can't refer to itself; cycles in configuration are
 * caught when the configuration is resolved.
 */
public record RewardRuleSet(RuleSetId id, int version, List<RuleGroup> groups, int maxRollDepth) {

    public static final int DEFAULT_MAX_ROLL_DEPTH = 1;

    public RewardRuleSet {
        Objects.requireNonNull(id, "id");
        if (version < 1) {
            throw new IllegalArgumentException("Rule set version must be 1 or later, got: " + version);
        }
        groups = List.copyOf(groups);
        if (groups.isEmpty()) {
            throw new IllegalArgumentException("Rule set " + id + " has no groups");
        }
        Set<String> ids = new HashSet<>();
        for (RuleGroup group : groups) {
            if (!ids.add(group.id())) {
                throw new IllegalArgumentException("Rule set " + id + " has group " + group.id() + " more than once");
            }
        }
        if (maxRollDepth < 0) {
            throw new IllegalArgumentException("Max roll depth must not be negative, got: " + maxRollDepth);
        }
        int depth = rollDepth(groups);
        if (depth > maxRollDepth) {
            throw new IllegalArgumentException("Rule set " + id + " rolls " + depth
                    + " level(s) deep, more than its max roll depth of " + maxRollDepth);
        }
    }

    public static RewardRuleSet of(String id, int version, RuleGroup... groups) {
        return new RewardRuleSet(new RuleSetId(id), version, List.of(groups), DEFAULT_MAX_ROLL_DEPTH);
    }

    /** How many levels of secondary rolls this rule set can cause, counting nested rule sets. */
    public int rollDepth() {
        return rollDepth(groups);
    }

    private static int rollDepth(List<RuleGroup> groups) {
        int depth = 0;
        for (RuleGroup group : groups) {
            for (Rule rule : group.rules()) {
                for (Action action : rule.actions()) {
                    if (action instanceof Action.Roll roll) {
                        int nested = roll.rules() == null ? 0 : roll.rules().rollDepth();
                        depth = Math.max(depth, 1 + nested);
                    }
                }
            }
        }
        return depth;
    }
}
