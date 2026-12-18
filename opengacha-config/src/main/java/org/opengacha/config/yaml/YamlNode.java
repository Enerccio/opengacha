package org.opengacha.config.yaml;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** A YAML value with its location. Mapping keys are always plain strings. */
public sealed interface YamlNode {

    Location location();

    /** One key of a mapping, with where the key itself is. */
    record Entry(String key, Location keyLocation, YamlNode value) {}

    record MapNode(Location location, Map<String, Entry> entries) implements YamlNode {
        public MapNode {
            entries = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(entries));
        }
    }

    record ListNode(Location location, List<YamlNode> items) implements YamlNode {
        public ListNode {
            items = List.copyOf(items);
        }
    }

    /** A scalar; {@code value} is null for a YAML null ({@code null}, {@code ~} or empty). */
    record ScalarNode(Location location, @Nullable String value) implements YamlNode {}
}
