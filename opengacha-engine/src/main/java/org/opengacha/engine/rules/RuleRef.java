package org.opengacha.engine.rules;

import org.opengacha.common.id.RuleSetId;

/** Which rule produced a grant or a roll: the rule set version, the group, and the rule's index in it. */
public record RuleRef(RuleSetId ruleSet, int version, String group, int rule) {}
