package org.opengacha.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.BannerId;
import org.opengacha.common.id.BannerTypeId;
import org.opengacha.common.id.PityPoolId;
import org.opengacha.common.id.Tag;

/** Banner types and banners (design §7.3, §14.4). */
class BannerConfigTest {

    private final LoadedConfig config = Examples.load();

    @Test
    void bannerTypesAndBannersLoad() {
        assertThat(config.bannerTypes().get(new BannerTypeId("rerun_character")).pityPool())
                .isEqualTo(new PityPoolId("limited_char"));
        BannerDef aria = config.banners().get(new BannerId("limited_aria_2027_01"));
        assertThat(aria.rateTable()).isEqualTo(new VersionRef("limited_char", 1));
        assertThat(config.bannerTags(aria.id()))
                .containsExactlyInAnyOrder(new Tag("aria"), new Tag("limited"), new Tag("character"));
    }

    @Test
    void overlaysChangeTheirRegionOnly() {
        BannerDef aria = config.banners().get(new BannerId("limited_aria_2027_01"));
        ZoneId berlin = ZoneId.of("Europe/Berlin");

        assertThat(aria.in("asia").start()).isEqualTo(new ScheduleTime.Local(LocalDateTime.parse("2027-01-15T11:00")));
        assertThat(aria.in("europe").start().in(berlin)).isEqualTo(Instant.parse("2027-01-16T10:00:00Z"));
        assertThat(aria.in("europe").end()).isEqualTo(aria.end());
        assertThat(aria.in("china").enabled()).isFalse();
        assertThat(aria.in("asia").enabled()).isTrue();
        assertThat(config.banners().get(new BannerId("weapon_2027_01")).start().in(berlin))
                .isEqualTo(Instant.parse("2027-01-15T02:00:00Z"));
    }

    private static List<String> problems(String yaml) {
        List<ConfigSource> sources = new ArrayList<>(Examples.sources());
        sources.add(new ConfigSource("test.yaml", yaml));
        return assertThatExceptionOfType(InvalidConfigException.class)
                .isThrownBy(() -> ConfigLoader.load(sources))
                .actual().problems().stream().map(Problem::toString).toList();
    }

    @Test
    void bannerTypeTagsMustFitThePityPool() {
        assertThat(problems("banner_types:\n  oops: { tags: [weapon], pity_pool: limited_char }\n")).containsExactly(
                "test.yaml:2:3: banner_types.oops: tags [weapon] must be a subset of pity pool limited_char's tags [character, limited]");
    }

    @Test
    void theRateTableMustUseTheTypesPityPool() {
        String yaml = """
                banner:
                  id: wrong
                  base:
                    banner_type: limited_weapon
                    rate_table: { id: limited_char, version: 1 }
                    schedule: { start: "2027-01-01T00:00:00Z", end: "2027-02-01T00:00:00Z" }
                """;

        assertThat(problems(yaml)).containsExactly("test.yaml:5:17: banner(wrong).base.rate_table: rate table limited_char v1 "
                + "uses pity pool limited_char, but banner type limited_weapon uses limited_weapon");
    }

    @Test
    void scheduleProblems() {
        String yaml = """
                banner:
                  id: wrong
                  base:
                    banner_type: limited_character
                    rate_table: { id: limited_char, version: 2 }
                    schedule: { start: "2027-01-01T00:00", start_local: "2027-01-01T00:00" }
                  overlays:
                    Europe: { enabled: maybe }
                """;

        assertThat(problems(yaml)).containsExactly(
                "test.yaml:6:15: banner(wrong).base.schedule: give either 'start' or 'start_local', not both",
                "test.yaml:6:15: banner(wrong).base.schedule: missing 'end' (an instant with an offset) or 'end_local' (each region's local time)",
                "test.yaml:5:17: banner(wrong).base.rate_table: unknown rate_table limited_char v2",
                "test.yaml:8:5: banner(wrong).overlays.Europe: not a region code: 'Europe'",
                "test.yaml:8:24: banner(wrong).overlays.Europe.enabled: expected true or false, got 'maybe'");
    }

    @Test
    void endBeforeStart() {
        String yaml = """
                banner:
                  id: wrong
                  base:
                    banner_type: limited_character
                    rate_table: { id: limited_char, version: 1 }
                    schedule: { start: "2027-02-01T00:00:00Z", end: "2027-01-01T00:00:00+01:00" }
                """;

        assertThat(problems(yaml)).containsExactly("test.yaml:2:3: banner(wrong).base.schedule: ends at or before it starts");
        assertThat(problems(yaml.replace("\"2027-02-01T00:00:00Z\"", "2027-02-01"))).containsExactly(
                "test.yaml:6:24: banner(wrong).base.schedule.start: expected an instant with an offset, e.g. 2027-01-15T02:00:00Z, got '2027-02-01'");
    }
}
