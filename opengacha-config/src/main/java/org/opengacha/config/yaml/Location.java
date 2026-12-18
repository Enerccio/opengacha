package org.opengacha.config.yaml;

/** Where a value is in a configuration file. Line and column count from 1. */
public record Location(String file, int line, int column) {

    /** For values that did not come from a file. */
    public static final Location NONE = new Location("", 0, 0);

    @Override
    public String toString() {
        return file + ":" + line + ":" + column;
    }
}
