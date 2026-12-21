package org.opengacha.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.region.Region;
import org.opengacha.server.config.OpenGachaProperties.RegionProperties;

class OpenGachaPropertiesTest {

    @Test
    void convertsValidRegions() {
        OpenGachaProperties properties = new OpenGachaProperties(List.of(
                new RegionProperties(1, "europe", "Europe/Berlin", "04:30"),
                new RegionProperties(2, "asia", "Asia/Tokyo", null)), null, null, null);

        assertThat(properties.validatedRegions())
                .containsExactly(
                        new Region(new RegionId(1), "europe", ZoneId.of("Europe/Berlin"), LocalTime.of(4, 30)),
                        new Region(new RegionId(2), "asia", ZoneId.of("Asia/Tokyo"), LocalTime.of(4, 0)));
    }

    @Test
    void requiresAtLeastOneRegion() {
        assertThatIllegalStateException()
                .isThrownBy(() -> new OpenGachaProperties(null, null, null, null).validatedRegions())
                .withMessageContaining("No regions configured");
        assertThatIllegalStateException()
                .isThrownBy(() -> new OpenGachaProperties(List.of(), null, null, null).validatedRegions())
                .withMessageContaining("No regions configured");
    }

    @Test
    void namesTheFaultySetting() {
        assertInvalid(new RegionProperties(null, "europe", "UTC", null), "opengacha.regions[0].id is required");
        assertInvalid(new RegionProperties(1, null, "UTC", null), "opengacha.regions[0].code is required");
        assertInvalid(new RegionProperties(1, "europe", null, null), "opengacha.regions[0].timezone is required");
        assertInvalid(new RegionProperties(1, "europe", "Mars/Olympus", null), "timezone is not a known time zone");
        assertInvalid(new RegionProperties(1, "europe", "UTC", "4am"), "daily-reset must be HH:mm");
        assertInvalid(new RegionProperties(1, "europe", "UTC", "25:00"), "daily-reset must be HH:mm");
        assertInvalid(new RegionProperties(0, "europe", "UTC", null), "Region ID must be between 1 and 32767");
        assertInvalid(new RegionProperties(1, "Europe!", "UTC", null), "Region code must match");
    }

    private static void assertInvalid(RegionProperties region, String expectedMessage) {
        assertThatIllegalStateException()
                .isThrownBy(() -> new OpenGachaProperties(List.of(region), null, null, null).validatedRegions())
                .withMessageContaining(expectedMessage);
    }

    @Test
    void authDefaults() {
        OpenGachaProperties none = new OpenGachaProperties(null, null, null, null);
        assertThat(none.sessionTtl()).isEqualTo(java.time.Duration.ofDays(30));
        assertThat(none.devIdentities()).isFalse();

        OpenGachaProperties set = new OpenGachaProperties(null,
                new OpenGachaProperties.AuthProperties(java.time.Duration.ofHours(2), true),
                new OpenGachaProperties.WalletProperties(java.time.Duration.ofDays(1), java.time.Duration.ZERO),
                new OpenGachaProperties.GachaProperties(java.util.Map.of("premium_paid", 160L), 5_000L, null, 300));
        assertThat(set.sessionTtl()).isEqualTo(java.time.Duration.ofHours(2));
        assertThat(set.devIdentities()).isTrue();
        assertThat(set.expiringSoon()).isEqualTo(java.time.Duration.ofDays(1));
        assertThat(set.expiryInterval()).isZero();
        assertThat(set.disclosureFunding()).containsEntry("premium_paid", 160L);
        assertThat(none.disclosureFunding()).isEmpty();
        assertThat(none.expiringSoon()).isEqualTo(java.time.Duration.ofDays(7));
        assertThat(none.expiryInterval()).isEqualTo(java.time.Duration.ofMinutes(5));
        assertThat(none.disclosureOptions()).isEqualTo(org.opengacha.config.disclosure.Disclosure.Options.DEFAULT);
        assertThat(set.disclosureOptions()).isEqualTo(new org.opengacha.config.disclosure.Disclosure.Options(5_000, 2_000, 300));
    }
}
