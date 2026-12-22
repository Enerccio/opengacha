package org.opengacha.designer.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.value.Ppm;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.LoadedConfig;
import org.opengacha.designer.workspace.Workspace;

class TableAnalysisTest {

    private static final CurrencyId STAR = new CurrencyId("exchange_star");

    private final LoadedConfig config;

    TableAnalysisTest(@TempDir Path directory) {
        Workspace workspace = new Workspace();
        workspace.createExample(directory);
        config = java.util.Objects.requireNonNull(workspace.snapshot().config());
    }

    private TableAnalysis analysis(String table) {
        ConfiguredTable found = config.rateTable(table, 1);
        return TableAnalysis.of(config, found, Setting.of(config, found).getFirst());
    }

    @Test
    void settingsStartWithPaidPremiumCurrency() {
        List<Setting> settings = Setting.of(config, config.rateTable("limited_char", 1));
        assertThat(settings).extracting(Setting::name).containsExactly(
                "limited_aria_2027_01, paid with 160 premium_paid", "limited_aria_2027_01, paid with 160 premium_free",
                "limited_aria_2027_01, paid with 1 ticket_limited");
        assertThat(Setting.of(config, config.rateTable("limited_duo", 1))).singleElement()
                .satisfies(setting -> assertThat(setting.banner()).isNull());
    }

    @Test
    void theSparkIsReachedAfterItsPriceInPulls() {
        TableAnalysis analysis = analysis("limited_char");
        assertThat(analysis.spark()).hasValue(200);
        assertThat(analysis.currencyPerPull().get(new CurrencyId("spark_limited"))).isCloseTo(1.0, within(1e-9));
        assertThat(analysis("limited_weapon").spark()).isEmpty();
    }

    @Test
    void theSimulationAgreesWithTheExactFigures() {
        TableAnalysis analysis = analysis("limited_char");
        TableAnalysis.Simulation simulation = analysis.simulate(null, 4_000, 400, 7);
        double exact = java.util.Objects.requireNonNull(analysis.disclosure().featured()).expectedPulls().doubleValue();
        assertThat(simulation.mean().orElseThrow()).isCloseTo(exact, within(3.0));
        assertThat(simulation.meanWithSpark().orElseThrow()).isLessThanOrEqualTo(simulation.mean().orElseThrow());
        assertThat(simulation.report().neverReachedGoal()).isZero();
        assertThat(analysis("limited_weapon").simulate(new ItemId("wpn_bow"), 500, 400, 7).report().neverReachedGoal()).isZero();
    }

    @Test
    void duplicatesGiveMoreBack() {
        List<TableAnalysis.Profile> profiles = analysis("limited_char").profiles();
        double none = profiles.get(0).currencyPerPull().get(STAR);
        double owned = profiles.get(1).currencyPerPull().get(STAR);
        double maxed = profiles.get(2).currencyPerPull().get(STAR);
        assertThat(none).isPositive().isLessThan(owned);
        assertThat(owned).isLessThan(maxed);
    }

    @Test
    void thePityCurveEndsAtCertainty() {
        List<Ppm> curve = TableAnalysis.pityCurve(config.rateTable("limited_char", 1).table(), 5);
        assertThat(curve).hasSize(90);
        assertThat(curve.get(72).value()).isEqualTo(6_000);
        assertThat(curve.get(73).value()).isEqualTo(66_000);
        assertThat(curve.getLast().value()).isEqualTo(Ppm.SCALE);
        assertThat(TableAnalysis.pityCurve(config.rateTable("limited_char", 1).table(), 3)).isEmpty();
    }
}
