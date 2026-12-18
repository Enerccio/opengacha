package org.opengacha.config;

import org.opengacha.config.yaml.Location;

/** One thing wrong with the configuration, and where. */
public record Problem(Location location, String path, String message) {

    @Override
    public String toString() {
        return location + ": " + (path.isEmpty() ? "" : path + ": ") + message;
    }
}
