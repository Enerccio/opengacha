package org.opengacha.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.common.id.Actor;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.RegionId;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.VersionRef;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.TestData;

/** The console's read models over the example configuration. */
@PersistenceTest
class AdminQueriesTest {

    private static final List<String> EXAMPLES = List.of("catalog.yaml", "limited_char.yaml", "limited_duo.yaml",
            "limited_spark.yaml", "limited_weapon.yaml", "rewards.yaml", "standard.yaml", "banners.yaml",
            "currencies.yaml", "acquisition.yaml", "shop.yaml");

    private TransactionRunner runner;
    private final CatalogOverview overview = new CatalogOverview();
    private final PlayerDirectory directory = new PlayerDirectory();
    private PlayerId player;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        clock.set(Instant.parse("2027-01-01T00:00:00Z"));
        RegionId europe = data.region("europe", "Europe/Berlin");
        data.region("asia", "Asia/Tokyo");
        data.region("china", "Asia/Shanghai");
        List<ConfigSource> sources = new ArrayList<>();
        for (String name : EXAMPLES) {
            try (InputStream in = AdminQueriesTest.class.getResourceAsStream("/opengacha/examples/" + name)) {
                sources.add(new ConfigSource(name, new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        var config = ConfigLoader.load(sources);
        RateTableVersions tables = new RateTableVersions(clock);
        runner.inTransaction(dsl -> {
            new CatalogImport(clock).importConfig(dsl, config, new Actor("alice"));
            tables.approve(dsl, new VersionRef("limited_char", 1), new Actor("bob"));
            tables.publish(dsl, new VersionRef("limited_char", 1), new Actor("bob"), null);
            return null;
        });
        player = data.player(europe);
    }

    @Test
    void catalogVersionsCarryTheirLifecycle() {
        List<VersionSummary> tables = runner.inTransaction(overview::rateTables);
        VersionSummary limited = tables.stream().filter(t -> t.id().equals("limited_char")).findFirst().orElseThrow();
        assertThat(limited.state()).isEqualTo("PUBLISHED");
        assertThat(limited.authoredBy()).isEqualTo("alice");
        assertThat(limited.approvedBy()).isEqualTo("bob");
        assertThat(limited.publishedBy()).isEqualTo("bob");
        assertThat(tables).filteredOn(t -> t.id().equals("standard")).extracting(VersionSummary::state).containsExactly("DRAFT");

        assertThat(runner.inTransaction(overview::banners)).extracting(VersionSummary::id)
                .contains("limited_aria_2027_01", "standard", "weapon_2027_01");
        assertThat(runner.inTransaction(overview::shops)).extracting(VersionSummary::id, VersionSummary::version)
                .contains(org.assertj.core.groups.Tuple.tuple("exchange_shop", 1));
        assertThat(runner.inTransaction(overview::currencies)).containsEntry("premium", "PREMIUM");
        assertThat(runner.inTransaction(overview::items)).contains("char_aria");
    }

    @Test
    void playersAreFoundByIdOrNewest() {
        List<PlayerSummary> newest = runner.inTransaction(dsl -> directory.newest(dsl, 500));
        List<PlayerSummary> byId = runner.inTransaction(dsl -> directory.search(dsl, String.valueOf(player.value()), 10));
        List<PlayerSummary> none = runner.inTransaction(dsl -> directory.search(dsl, "no such player name", 10));
        assertThat(newest).extracting(PlayerSummary::id).contains(player);
        assertThat(byId).extracting(PlayerSummary::id).containsExactly(player);
        assertThat(none).isEmpty();
    }
}
