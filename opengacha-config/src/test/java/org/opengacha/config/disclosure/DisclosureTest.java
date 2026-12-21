package org.opengacha.config.disclosure;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.Golden;
import org.opengacha.config.LoadedConfig;
import org.opengacha.engine.ReferenceRules;
import org.opengacha.engine.event.Funding;

/** Plan 4.5: the disclosure is generated from the rate table; golden files pin its exact output. */
class DisclosureTest {

    private static final List<Funding> PAID = List.of(Funding.of("premium_paid", 160));

    private final LoadedConfig config = ConfigLoader.load(sources());

    private static List<ConfigSource> sources() {
        try (var files = java.nio.file.Files.list(Path.of("src/main/resources/opengacha/examples"))) {
            return files.filter(file -> file.toString().endsWith(".yaml")).sorted().map(file -> {
                try {
                    return ConfigSource.of(file);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }).toList();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private Disclosure disclosure(String table) {
        return Disclosure.of(config.rateTable(table, 1), ReferenceRules.LIMITED_BANNER, config.itemCatalog(), PAID);
    }

    @Test
    void limitedCharacterBanner() {
        Disclosure disclosure = disclosure("limited_char");

        assertThat(disclosure.tiers()).extracting(Disclosure.TierOdds::basePpm).containsExactly(6_000, 51_000, 943_000);
        assertThat(disclosure.tiers().getFirst().consolidatedPpm()).as("about 1.6 % with pity").isBetween(15_000, 17_000);
        assertThat(disclosure.featured()).isNotNull();
        assertThat(disclosure.featured().worstCase()).isEqualTo(180);
        assertThat(disclosure.secondaryRolls()).singleElement().satisfies(roll -> {
            assertThat(roll.rateTable()).isEqualTo("cosmetic_roll");
            assertThat(roll.trigger()).isEqualTo("not (rarity 5)");
        });
        Golden.check(Path.of("limited_char.json"), DisclosureRenderer.json(disclosure));
        Golden.check(Path.of("limited_char.md"), DisclosureRenderer.markdown(disclosure));
    }

    @Test
    void itemProbabilitiesAddUpToOne() {
        for (String table : List.of("limited_char", "limited_weapon", "limited_spark", "standard", "limited_duo")) {
            Disclosure disclosure = disclosure(table);
            java.math.BigInteger denominator = java.math.BigInteger.ONE;
            for (Disclosure.ItemOdds item : disclosure.items()) {
                denominator = lcm(denominator, new java.math.BigInteger(item.denominator()));
            }
            java.math.BigInteger total = java.math.BigInteger.ZERO;
            for (Disclosure.ItemOdds item : disclosure.items()) {
                total = total.add(new java.math.BigInteger(item.numerator())
                        .multiply(denominator.divide(new java.math.BigInteger(item.denominator()))));
            }
            assertThat(total).as(table).isEqualTo(denominator);
        }
    }

    @Test
    void otherBanners() {
        Golden.check(Path.of("limited_duo.md"), DisclosureRenderer.markdown(disclosure("limited_duo")));
        Golden.check(Path.of("standard.md"), DisclosureRenderer.markdown(disclosure("standard")));
        Golden.check(Path.of("limited_spark.md"), DisclosureRenderer.markdown(disclosure("limited_spark")));
        assertThat(disclosure("limited_spark").featured().worstCase()).as("no pity: unbounded").isNull();
    }

    @Test
    void percentFormatting() {
        assertThat(DisclosureRenderer.percent(6_000)).isEqualTo("0.6000 %");
        assertThat(DisclosureRenderer.percent(1_000_000)).isEqualTo("100.0000 %");
        assertThat(DisclosureRenderer.percent(1)).isEqualTo("0.0001 %");
    }

    private static java.math.BigInteger lcm(java.math.BigInteger a, java.math.BigInteger b) {
        return a.divide(a.gcd(b)).multiply(b);
    }
}
