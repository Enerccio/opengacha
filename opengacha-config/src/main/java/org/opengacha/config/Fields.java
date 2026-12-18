package org.opengacha.config;

import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.yaml.Location;
import org.opengacha.config.yaml.YamlNode;

/**
 * Reads the keys of one mapping. Every key that is never asked for is reported as unknown by
 * {@link #finish()}, so a typo is an error instead of a silently ignored setting.
 */
final class Fields {

    private final YamlNode.MapNode map;
    private final String path;
    private final Problems problems;
    private final Set<String> used = new HashSet<>();

    private Fields(YamlNode.MapNode map, String path, Problems problems) {
        this.map = map;
        this.path = path;
        this.problems = problems;
    }

    /** The fields of {@code node}, or null (and a problem) if it is not a mapping. */
    static @Nullable Fields of(@Nullable YamlNode node, String path, Problems problems) {
        if (node instanceof YamlNode.MapNode map) {
            return new Fields(map, path, problems);
        }
        if (node != null) {
            problems.add(node.location(), path, "expected a mapping");
        }
        return null;
    }

    Location location() {
        return map.location();
    }

    String path() {
        return path;
    }

    String path(String key) {
        return path.isEmpty() ? key : path + "." + key;
    }

    /** All keys of the mapping, in file order. Marks none of them as read. */
    java.util.List<String> keys() {
        return java.util.List.copyOf(map.entries().keySet());
    }

    Location keyLocation(String key) {
        return map.entries().get(key).keyLocation();
    }

    boolean has(String key) {
        YamlNode.Entry entry = map.entries().get(key);
        return entry != null && !(entry.value() instanceof YamlNode.ScalarNode scalar && scalar.value() == null);
    }

    /** The value of {@code key}; null if absent or YAML null. */
    @Nullable YamlNode optional(String key) {
        used.add(key);
        YamlNode.Entry entry = map.entries().get(key);
        if (entry == null || (entry.value() instanceof YamlNode.ScalarNode scalar && scalar.value() == null)) {
            return null;
        }
        return entry.value();
    }

    /** The value of {@code key}; null and a problem if it is missing. */
    @Nullable YamlNode required(String key) {
        YamlNode value = optional(key);
        if (value == null) {
            problems.add(map.location(), path, "missing required key '" + key + "'");
        }
        return value;
    }

    /** Reports every key that was never read. */
    void finish() {
        for (YamlNode.Entry entry : map.entries().values()) {
            if (!used.contains(entry.key())) {
                problems.add(entry.keyLocation(), path, "unknown key '" + entry.key() + "'");
            }
        }
    }
}
