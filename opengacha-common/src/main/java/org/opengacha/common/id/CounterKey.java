package org.opengacha.common.id;

/** Name of a pity counter inside a pity pool, such as {@code since_5} or {@code lost_5050}. */
public record CounterKey(String value) {

    public CounterKey {
        Slugs.require(value, "Counter key");
    }

    @Override
    public String toString() {
        return value;
    }
}
