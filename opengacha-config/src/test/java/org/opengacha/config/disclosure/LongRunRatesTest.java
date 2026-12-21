package org.opengacha.config.disclosure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.ConfigWriter;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.InvalidConfigException;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.LongRunRates;
import org.opengacha.engine.ReferenceRules;
import org.opengacha.engine.event.Funding;
import org.opengacha.simulator.StateLimitException;

/** {@code long_run_rates}: exact by default, simulated on request; the state limit for exact rates. */
class LongRunRatesTest {

    private static final List<Funding> PAID = List.of(Funding.of("premium_paid", 160));
    private static final String PITY_POOL_LINE = "  pity_pool: limited_char\n";

    private static LoadedConfig load(UnaryOperator<String> limitedChar) {
        try (var files = Files.list(Path.of("src/main/resources/opengacha/examples"))) {
            return ConfigLoader.load(files.filter(file -> file.toString().endsWith(".yaml")).sorted().map(file -> {
                try {
                    String text = Files.readString(file);
                    String name = file.getFileName().toString();
                    return new ConfigSource(name, name.equals("limited_char.yaml") ? limitedChar.apply(text) : text);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).toList());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String with(String text, String line) {
        assertThat(text).contains(PITY_POOL_LINE);
        return text.replace(PITY_POOL_LINE, PITY_POOL_LINE + line);
    }

    @Test
    void exactIsTheDefaultAndSimulatedChangesTheHash() {
        ConfiguredTable exact = load(UnaryOperator.identity()).rateTable("limited_char", 1);
        ConfiguredTable explicit = load(text -> with(text, "  long_run_rates: exact\n")).rateTable("limited_char", 1);
        LoadedConfig simulatedConfig = load(text -> with(text, "  long_run_rates: simulated\n"));
        ConfiguredTable simulated = simulatedConfig.rateTable("limited_char", 1);

        assertThat(exact.longRunRates()).isEqualTo(LongRunRates.EXACT);
        assertThat(explicit.hash()).as("writing the default changes nothing").isEqualTo(exact.hash());
        assertThat(simulated.longRunRates()).isEqualTo(LongRunRates.SIMULATED);
        assertThat(simulated.hash()).as("what players are told changes, so the version's identity does").isNotEqualTo(exact.hash());

        String snapshot = ConfigWriter.snapshot(simulated, simulatedConfig);
        assertThat(snapshot).contains("long_run_rates: simulated");
        ConfiguredTable reloaded = ConfigLoader.load(new ConfigSource("snapshot.yaml", snapshot)).rateTable("limited_char", 1);
        assertThat(reloaded.longRunRates()).isEqualTo(LongRunRates.SIMULATED);
        assertThat(reloaded.hash()).isEqualTo(simulated.hash());
        assertThat(ConfigWriter.snapshot(exact, load(UnaryOperator.identity()))).doesNotContain("long_run_rates");
    }

    @Test
    void unknownMethodIsAProblem() {
        assertThatExceptionOfType(InvalidConfigException.class)
                .isThrownBy(() -> load(text -> with(text, "  long_run_rates: guessed\n")))
                .satisfies(e -> assertThat(e.problems()).anySatisfy(problem ->
                        assertThat(problem.toString()).contains("long_run_rates").contains("exact, simulated")));
    }

    @Test
    void simulatedDisclosureSaysSoAndGivesMargins() {
        LoadedConfig config = load(text -> with(text, "  long_run_rates: simulated\n"));
        Disclosure disclosure = Disclosure.of(config.rateTable("limited_char", 1), ReferenceRules.LIMITED_BANNER,
                config.itemCatalog(), PAID, new Disclosure.Options(10, 300, 500));

        assertThat(disclosure.simulation()).isNotNull();
        assertThat(disclosure.simulation().players()).isEqualTo(300);
        assertThat(disclosure.simulation().pullsPerPlayer()).as("raised to four worst cases").isEqualTo(720);
        assertThat(disclosure.tiers()).allSatisfy(tier -> assertThat(tier.consolidatedMarginPpm()).isNotNull().isPositive());
        assertThat(disclosure.tiers().getFirst().consolidatedPpm()).isBetween(14_000, 18_000);
        assertThat(disclosure.tiers()).extracting(Disclosure.TierOdds::basePpm).containsExactly(6_000, 51_000, 943_000);
        assertThat(disclosure.featured().worstCase()).isEqualTo(180);
        assertThat(disclosure.secondaryRolls()).singleElement()
                .satisfies(roll -> assertThat(roll.triggerPpm()).isBetween(900_000, 1_000_000));

        String markdown = DisclosureRenderer.markdown(disclosure);
        assertThat(markdown).contains("**simulated**", "300 players × 720 pulls", " ± ");
        assertThat(DisclosureRenderer.json(disclosure)).contains("\"simulation\"", "\"consolidated_margin_ppm\"");
        assertThat(Disclosure.of(config.rateTable("limited_char", 1), ReferenceRules.LIMITED_BANNER,
                config.itemCatalog(), PAID, new Disclosure.Options(10, 300, 500))).as("same seed, same figures")
                .isEqualTo(disclosure);
    }

    @Test
    void exactDisclosureRespectsTheStateLimit() {
        LoadedConfig config = load(UnaryOperator.identity());
        assertThatExceptionOfType(StateLimitException.class).isThrownBy(() -> Disclosure.of(config.rateTable("limited_char", 1),
                ReferenceRules.LIMITED_BANNER, config.itemCatalog(), PAID, new Disclosure.Options(1_000, 2, 1)));
        Disclosure disclosure = Disclosure.of(config.rateTable("limited_char", 1), ReferenceRules.LIMITED_BANNER,
                config.itemCatalog(), PAID);
        assertThat(disclosure.simulation()).isNull();
        assertThat(DisclosureRenderer.json(disclosure)).doesNotContain("simulation").doesNotContain("margin");
    }
}
