package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Snapshots load back to the same model and the same hash. */
class ConfigWriterTest {

    private final LoadedConfig config = Examples.load();

    @Test
    void everyExampleTableRoundTrips() {
        for (ConfiguredTable table : config.rateTables().values()) {
            String snapshot = ConfigWriter.snapshot(table, config);
            LoadedConfig loaded = ConfigLoader.load(new ConfigSource("snapshot.yaml", snapshot));
            ConfiguredTable again = loaded.rateTable(table.ref().id(), table.ref().version());

            assertThat(again.table()).as(table.ref().toString()).isEqualTo(table.table());
            assertThat(again.rules()).as(table.ref().toString()).isEqualTo(table.rules());
            assertThat(again.hash()).as(table.ref().toString()).isEqualTo(table.hash());
            assertThat(ConfigWriter.snapshot(again, loaded)).as("writing is stable").isEqualTo(snapshot);
        }
    }

    @Test
    void snapshotHoldsOnlyWhatTheTableUses() {
        String snapshot = ConfigWriter.snapshot(config.rateTable("limited_char", 1), config);

        assertThat(snapshot).contains("cosmetic_roll", "std_pull_rewards", "cos_a", "char_aria")
                .doesNotContain("wpn_halberd", "limited_weapon", "char_bren");
        Golden.check(Path.of("snapshot_limited_char.yaml"), snapshot);
    }
}
