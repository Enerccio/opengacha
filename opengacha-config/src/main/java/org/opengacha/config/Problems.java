package org.opengacha.config;

import java.util.ArrayList;
import java.util.List;
import org.opengacha.config.yaml.Location;

/** Collects problems while loading, so that one run reports all of them. */
final class Problems {

    private final List<Problem> problems = new ArrayList<>();

    void add(Location location, String path, String message) {
        problems.add(new Problem(location, path, message));
    }

    boolean isEmpty() {
        return problems.isEmpty();
    }

    int size() {
        return problems.size();
    }

    void throwIfAny() {
        if (!problems.isEmpty()) {
            throw new InvalidConfigException(problems);
        }
    }
}
