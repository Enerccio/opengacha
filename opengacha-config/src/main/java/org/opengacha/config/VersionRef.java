package org.opengacha.config;

/** A versioned reference such as {@code { id: limited_char, version: 3 }}. */
public record VersionRef(String id, int version) {

    @Override
    public String toString() {
        return id + " v" + version;
    }
}
