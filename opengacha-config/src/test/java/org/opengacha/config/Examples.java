package org.opengacha.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/** The example configuration files in src/main/resources/opengacha/examples. */
final class Examples {

    static final Path DIRECTORY = Path.of("src/main/resources/opengacha/examples");

    private Examples() {}

    static List<ConfigSource> sources() {
        try (Stream<Path> files = Files.list(DIRECTORY)) {
            return files.filter(file -> file.toString().endsWith(".yaml")).sorted().map(Examples::read).toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static LoadedConfig load() {
        return ConfigLoader.load(sources());
    }

    static ConfigSource read(Path file) {
        try {
            return ConfigSource.of(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static ConfigSource catalog() {
        return read(DIRECTORY.resolve("catalog.yaml"));
    }
}
