package org.opengacha.engine.rules;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Rules evaluated together. {@link Match#ALL}: every matching rule fires. {@link Match#FIRST}: only
 * the first matching rule in order fires.
 */
public record RuleGroup(String id, Match match, List<Rule> rules) {

    public enum Match {
        ALL,
        FIRST
    }

    private static final Pattern SLUG = Pattern.compile("[a-z][a-z0-9_]{0,63}");

    public RuleGroup {
        if (id == null || !SLUG.matcher(id).matches()) {
            throw new IllegalArgumentException("Rule group ID must match [a-z][a-z0-9_]{0,63}, got: " + id);
        }
        Objects.requireNonNull(match, "match");
        rules = List.copyOf(rules);
        if (rules.isEmpty()) {
            throw new IllegalArgumentException("Rule group " + id + " has no rules");
        }
    }

    public static RuleGroup all(String id, Rule... rules) {
        return new RuleGroup(id, Match.ALL, List.of(rules));
    }

    public static RuleGroup first(String id, Rule... rules) {
        return new RuleGroup(id, Match.FIRST, List.of(rules));
    }
}
