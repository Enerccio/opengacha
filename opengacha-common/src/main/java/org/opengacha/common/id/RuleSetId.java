package org.opengacha.common.id;

/** Identifier of a pull reward rule set. Together with a version number it names one frozen rule set. */
public record RuleSetId(String value) {

    public RuleSetId {
        Slugs.require(value, "Rule set ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
