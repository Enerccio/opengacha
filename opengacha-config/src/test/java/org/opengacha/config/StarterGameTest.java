package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** The starter game in examples/ is valid. */
class StarterGameTest {

    @Test
    void loads() throws Exception {
        LoadedConfig config = ConfigLoader.load(new ConfigSource("game.yaml", Files.readString(Path.of("../examples/starter/game.yaml"))));
        assertThat(config).isNotNull();
    }
}
