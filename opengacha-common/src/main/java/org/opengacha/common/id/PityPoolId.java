package org.opengacha.common.id;

/** Identifier of a pity pool: a set of counters shared by every banner that uses it. */
public record PityPoolId(String value) {

    public PityPoolId {
        Slugs.require(value, "Pity pool ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
