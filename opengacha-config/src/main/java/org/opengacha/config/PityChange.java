package org.opengacha.config;

/** One difference between two rate table versions. */
public record PityChange(Impact impact, String where, String description) {

    @Override
    public String toString() {
        return impact + " " + where + ": " + description;
    }
}
