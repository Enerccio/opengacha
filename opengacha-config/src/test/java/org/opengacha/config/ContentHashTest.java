package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Plan 4.3: the hash follows meaning, not formatting. */
class ContentHashTest {

    private static String hash(String table, String file, String text) {
        List<ConfigSource> sources = new ArrayList<>(Examples.sources().stream()
                .filter(source -> !source.name().equals(file)).toList());
        sources.add(new ConfigSource(file, text));
        return ConfigLoader.load(sources).rateTable(table, 1).hash();
    }

    private static String example(String file) throws Exception {
        return Files.readString(Examples.DIRECTORY.resolve(file));
    }

    @Test
    void formattingCommentsAndKeyOrderDoNotChangeTheHash() throws Exception {
        String original = example("limited_char.yaml");
        String reformatted = original
                .replace("# design.md", "# reworded comment, design.md")
                .replace("base: 6_000                     # 0.6 %", "base: 6000")
                .replace("weight_scale: 1_000_000\n", "")
                .replace("  id: limited_char\n  version: 1\n", "  version: 1\n  id: limited_char\n")
                .replace("off_rate: { ref: pool_standard_5 }", "off_rate:\n        ref: pool_standard_5");

        assertThat(reformatted).isNotEqualTo(original);
        assertThat(hash("limited_char", "limited_char.yaml", reformatted))
                .isEqualTo(Examples.load().rateTable("limited_char", 1).hash());
    }

    @Test
    void anyChangeThatMattersChangesTheHash() throws Exception {
        String base = Examples.load().rateTable("limited_char", 1).hash();
        String original = example("limited_char.yaml");

        assertThat(hash("limited_char", "limited_char.yaml", original.replace("base: 6_000", "base: 6_001"))).isNotEqualTo(base);
        assertThat(hash("limited_char", "limited_char.yaml", original.replace("[char_x, char_y, char_z]", "[char_y, char_x, char_z]")))
                .as("featured order is part of the randomness contract").isNotEqualTo(base);
        assertThat(hash("limited_char", "limited_char.yaml", original.replace("resets: [since_5, since_4]", "resets: [since_4, since_5]")))
                .as("reset order is not").isEqualTo(base);
    }

    @Test
    void theHashCoversPinnedRulesAndSecondaryTables() throws Exception {
        String base = Examples.load().rateTable("limited_char", 1).hash();
        String rewards = example("rewards.yaml");

        assertThat(hash("limited_char", "rewards.yaml", rewards.replace("amount: 10", "amount: 11"))).isNotEqualTo(base);
        assertThat(hash("limited_char", "rewards.yaml", rewards.replace("base: 20_000", "base: 30_000")))
                .as("the consolation roll's own table").isNotEqualTo(base);
    }

    @Test
    void hashesArePinned() throws Exception {
        LoadedConfig config = Examples.load();
        StringBuilder actual = new StringBuilder();
        config.rateTables().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey(
                        java.util.Comparator.comparing(VersionRef::toString)))
                .forEach(entry -> actual.append(entry.getKey()).append(' ').append(entry.getValue().hash()).append('\n'));

        Golden.check(Path.of("hashes.txt"), actual.toString());
    }
}
