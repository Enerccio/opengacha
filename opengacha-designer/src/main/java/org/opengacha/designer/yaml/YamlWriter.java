package org.opengacha.designer.yaml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/** Writes new values the way the example files are written: short collections on one line. */
final class YamlWriter {

    private static final int LINE = 100;

    private YamlWriter() {}

    /** Mappings, lists, strings and null only, as {@link YamlText#documents()} has them. */
    static @Nullable Object plain(@Nullable Object value) {
        return switch (value) {
            case null -> null;
            case Map<?, ?> map -> {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((key, item) -> copy.put(String.valueOf(key), plain(item)));
                yield copy;
            }
            case Iterable<?> list -> {
                List<Object> copy = new ArrayList<>();
                list.forEach(item -> copy.add(plain(item)));
                yield copy;
            }
            default -> String.valueOf(value);
        };
    }

    static String scalar(@Nullable String value) {
        if (value == null) {
            return "null";
        }
        // a colon is quoted even where YAML allows it, since times read as something else elsewhere
        if (!value.isEmpty() && !value.contains(":") && !value.contains("\n") && isPlain(value)) {
            return value;
        }
        return quoted(value);
    }

    private static boolean isPlain(String value) {
        try {
            return List.of(List.of(value)).equals(YamlText.of("[" + value + "]").documents())
                    && List.of(Map.of("k", value)).equals(YamlText.of("k: " + value).documents());
        } catch (RuntimeException e) {
            return false;
        }
    }

    static String quoted(String value) {
        StringBuilder out = new StringBuilder("\"");
        value.chars().forEach(c -> {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20 || c == 0x7f || c == 0x85 || c == 0x2028 || c == 0x2029 || c == 0xfeff) {
                        out.append(String.format("\\u%04x", c));
                    } else {
                        out.append((char) c);
                    }
                }
            }
        });
        return out.append('"').toString();
    }

    /** On one line. */
    static String flow(@Nullable Object value) {
        return switch (value) {
            case null -> "null";
            case Map<?, ?> map when map.isEmpty() -> "{}";
            case Map<?, ?> map -> map.entrySet().stream()
                    .map(entry -> scalar((String) entry.getKey()) + ": " + flow(entry.getValue()))
                    .collect(Collectors.joining(", ", "{ ", " }"));
            case List<?> list -> list.stream().map(YamlWriter::flow).collect(Collectors.joining(", ", "[", "]"));
            default -> scalar((String) value);
        };
    }

    /** Over several lines; the first starts where the caller is, at column {@code indent}. */
    static String block(@Nullable Object value, int indent) {
        String pad = "\n" + " ".repeat(indent);
        return switch (value) {
            case Map<?, ?> map when !map.isEmpty() -> map.entrySet().stream()
                    .map(entry -> entry(scalar((String) entry.getKey()), entry.getValue(), indent))
                    .collect(Collectors.joining(pad));
            case List<?> list when !list.isEmpty() -> list.stream()
                    .map(item -> "- " + (fits(item, indent + 2) ? flow(item) : block(item, indent + 2)))
                    .collect(Collectors.joining(pad));
            case null, default -> flow(value);
        };
    }

    static String entry(String key, @Nullable Object value, int indent) {
        if (fits(value, indent + key.length() + 2)) {
            return key + ": " + flow(value);
        }
        return key + ":\n" + " ".repeat(indent + 2) + block(value, indent + 2);
    }

    private static boolean fits(@Nullable Object value, int column) {
        return !(value instanceof Map || value instanceof List) || depth(value) <= 3 && column + flow(value).length() <= LINE;
    }

    private static int depth(@Nullable Object value) {
        return switch (value) {
            case Map<?, ?> map -> 1 + map.values().stream().mapToInt(YamlWriter::depth).max().orElse(0);
            case List<?> list -> 1 + list.stream().mapToInt(YamlWriter::depth).max().orElse(0);
            case null, default -> 0;
        };
    }
}
