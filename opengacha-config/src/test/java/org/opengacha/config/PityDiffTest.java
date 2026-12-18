package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Plan 4.4: what a new rate table version changes for players' kept counters. */
class PityDiffTest {

    private static final String POOLS_END = "rate_table:";

    /**
     * Loads limited_char v1 and a v2 with one text change. The v2 file shares v1's pity pool unless
     * the change touches it, in which case it defines its own.
     */
    private static PityDiff diff(String replace, String with) throws Exception {
        String original = Files.readString(Examples.DIRECTORY.resolve("limited_char.yaml"));
        String changed = original.replace(replace, with);
        assertThat(changed).as("the replacement applies").isNotEqualTo(original);
        changed = changed.replace("version: 1\n  pity_pool", "version: 2\n  pity_pool");
        String header = changed.substring(0, changed.indexOf(POOLS_END));
        if (header.equals(original.substring(0, original.indexOf(POOLS_END)))) {
            changed = changed.substring(changed.indexOf(POOLS_END));
        } else {
            changed = changed.replace("pity_pools:\n  limited_char:", "pity_pools:\n  limited_char_v2:")
                    .replace("pity_pool: limited_char", "pity_pool: limited_char_v2");
        }
        List<ConfigSource> sources = new ArrayList<>(Examples.sources());
        sources.add(new ConfigSource("limited_char_v2.yaml", changed));
        LoadedConfig config = ConfigLoader.load(sources);
        return PityDiff.compare(config.rateTable("limited_char", 1).table(), config.rateTable("limited_char", 2).table());
    }

    private static List<String> changes(PityDiff diff) {
        return diff.changes().stream().map(PityChange::toString).toList();
    }

    @Test
    void identicalTablesHaveNoChanges() throws Exception {
        PityDiff diff = diff("featured: [char_aria]", "featured: [char_aria]  # same");

        assertThat(diff.changes()).isEmpty();
        assertThat(diff.requiresConfirmation()).isFalse();
    }

    @Test
    void newFeaturedItemIsNeutral() throws Exception {
        assertThat(changes(diff("featured: [char_aria]", "featured: [char_bren]"))).containsExactly(
                "NEUTRAL tier 5: featured items change from [char_aria] to [char_bren]",
                "NEUTRAL tier 5: items added [char_bren], removed [char_aria]");
    }

    @Test
    void earlierHardPityIsFavourable() throws Exception {
        assertThat(changes(diff("hard: 90", "hard: 80"))).containsExactly(
                "FAVOURABLE tier 5: higher or equal rate on every pull: base 6000 ppm, linear curve, hard pity 90 → base 6000 ppm, linear curve, hard pity 80");
    }

    @Test
    void laterSoftPityIsUnfavourable() throws Exception {
        assertThat(changes(diff("start: 74", "start: 76"))).containsExactly(
                "UNFAVOURABLE tier 5: lower rate on 16 pull(s): base 6000 ppm, linear curve, hard pity 90 → base 6000 ppm, linear curve, hard pity 90");
    }

    @Test
    void mixedRateChangeIsUnfavourable() throws Exception {
        PityDiff diff = diff("base: 6_000                     # 0.6 %\n      pity:\n        counter: since_5\n        hard: 90\n        curve: { type: linear, start: 74",
                "base: 7_000\n      pity:\n        counter: since_5\n        hard: 90\n        curve: { type: linear, start: 76");

        assertThat(changes(diff)).containsExactly("UNFAVOURABLE tier 5: higher rate on 73 pull(s) but lower on 16: "
                + "base 6000 ppm, linear curve, hard pity 90 → base 7000 ppm, linear curve, hard pity 90");
    }

    @Test
    void guaranteeChanges() throws Exception {
        assertThat(changes(diff("guarantee: { counter: lost_5050, after_losses: 1 }", "guarantee: { counter: lost_5050, after_losses: 2 }")))
                .containsExactly("UNFAVOURABLE tier 5 rate-up guarantee: needs 2 instead of 1");
        assertThat(changes(diff("      guarantee: { counter: lost_5050, after_losses: 1 }\n", "")))
                .containsExactly("UNFAVOURABLE tier 5 rate-up guarantee: is removed");
        assertThat(changes(diff("featured_share: 500_000         # 50/50", "featured_share: 750_000")))
                .containsExactly("FAVOURABLE tier 5: featured share changes from 500000 ppm to 750000 ppm");
    }

    @Test
    void removedCounterLosesProgress() throws Exception {
        PityDiff diff = diff("counters: [since_5, since_4, lost_5050, lost_4_5050, fate_points]",
                "counters: [since_5, since_4, lost_5050, lost_4_5050]");

        assertThat(changes(diff)).containsExactly(
                "UNFAVOURABLE pity pool: changes from limited_char to limited_char_v2; counters do not carry over",
                "UNFAVOURABLE counter fate_points: is removed; players lose its progress");
        assertThat(diff.requiresConfirmation()).isTrue();
    }
}
