package org.opengacha.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** One configuration file: a name for error messages, and its YAML text. */
public record ConfigSource(String name, String text) {

    public ConfigSource {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(text, "text");
    }

    public static ConfigSource of(Path file) throws IOException {
        return new ConfigSource(file.getFileName().toString(), Files.readString(file, StandardCharsets.UTF_8));
    }
}
