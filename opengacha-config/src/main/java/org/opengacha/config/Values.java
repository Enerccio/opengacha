package org.opengacha.config;

import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.yaml.YamlNode;

/** Reads scalar values, turning every mismatch into a problem and a null. */
final class Values {

    private static final Pattern INTEGER = Pattern.compile("-?[0-9][0-9_]*");

    private final Problems problems;

    Values(Problems problems) {
        this.problems = problems;
    }

    @Nullable String text(@Nullable YamlNode node, String path) {
        if (node == null) {
            return null;
        }
        if (node instanceof YamlNode.ScalarNode scalar && scalar.value() != null) {
            return scalar.value();
        }
        problems.add(node.location(), path, "expected a single value");
        return null;
    }

    @Nullable Long integer(@Nullable YamlNode node, String path, long min, long max) {
        String text = text(node, path);
        if (text == null) {
            return null;
        }
        if (!INTEGER.matcher(text).matches()) {
            problems.add(node.location(), path, "expected a whole number, got '" + text + "'");
            return null;
        }
        long value;
        try {
            value = Long.parseLong(text.replace("_", ""));
        } catch (NumberFormatException e) {
            problems.add(node.location(), path, "number out of range: " + text);
            return null;
        }
        if (value < min || value > max) {
            problems.add(node.location(), path, "must be between " + min + " and " + max + ", got " + value);
            return null;
        }
        return value;
    }

    @Nullable Integer integer(@Nullable YamlNode node, String path, int min, int max) {
        Long value = integer(node, path, (long) min, (long) max);
        return value == null ? null : value.intValue();
    }

    @Nullable Boolean bool(@Nullable YamlNode node, String path) {
        String text = text(node, path);
        if (text == null) {
            return null;
        }
        return switch (text) {
            case "true" -> true;
            case "false" -> false;
            default -> {
                problems.add(node.location(), path, "expected true or false, got '" + text + "'");
                yield null;
            }
        };
    }

    @Nullable List<YamlNode> list(@Nullable YamlNode node, String path) {
        if (node == null) {
            return null;
        }
        if (node instanceof YamlNode.ListNode list) {
            return list.items();
        }
        problems.add(node.location(), path, "expected a list");
        return null;
    }

    /** A value converted by {@code parse}; an {@link IllegalArgumentException} becomes a problem. */
    <T> @Nullable T parsed(@Nullable YamlNode node, String path, Function<String, T> parse) {
        String text = text(node, path);
        if (text == null) {
            return null;
        }
        try {
            return parse.apply(text);
        } catch (IllegalArgumentException e) {
            problems.add(node.location(), path, e.getMessage());
            return null;
        }
    }

    /** One of {@code choices}. */
    @Nullable String choice(@Nullable YamlNode node, String path, List<String> choices) {
        String text = text(node, path);
        if (text != null && !choices.contains(text)) {
            problems.add(node.location(), path, "must be one of " + String.join(", ", choices) + ", got '" + text + "'");
            return null;
        }
        return text;
    }
}
