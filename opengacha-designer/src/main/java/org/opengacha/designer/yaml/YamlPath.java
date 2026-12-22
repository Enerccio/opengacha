package org.opengacha.designer.yaml;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a value is in a file: the document (from 0), then mapping keys and list positions.
 *
 * @param steps a {@link String} for a key, an {@link Integer} for a list position
 */
public record YamlPath(int document, List<Object> steps) {

    public YamlPath {
        steps = List.copyOf(steps);
        for (Object step : steps) {
            if (!(step instanceof String) && !(step instanceof Integer)) {
                throw new IllegalArgumentException("A step is a key or a position, got: " + step);
            }
        }
    }

    public static YamlPath of(int document, Object... steps) {
        return new YamlPath(document, List.of(steps));
    }

    public YamlPath then(Object... more) {
        List<Object> all = new ArrayList<>(steps);
        all.addAll(List.of(more));
        return new YamlPath(document, all);
    }

    public YamlPath parent() {
        return new YamlPath(document, steps.subList(0, steps.size() - 1));
    }

    public Object last() {
        return steps.getLast();
    }

    /** As problems name it, such as {@code rate_table.tiers[0].base}. */
    @Override
    public String toString() {
        StringBuilder out = new StringBuilder();
        for (Object step : steps) {
            if (step instanceof Integer) {
                out.append('[').append(step).append(']');
            } else {
                out.append(out.isEmpty() ? "" : ".").append(step);
            }
        }
        return out.toString();
    }
}
