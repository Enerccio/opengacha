package org.opengacha.designer.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opengacha.designer.workspace.Definition;
import org.opengacha.designer.workspace.Snapshot;
import org.opengacha.designer.workspace.Workspace;
import org.opengacha.designer.yaml.YamlPath;
import org.opengacha.designer.yaml.YamlText;

class UiHelpersTest {

    @Test
    void ratesAreShownInPercentAndWrittenInPartsPerMillion() {
        assertThat(Percent.show("6_000")).isEqualTo("0.6");
        assertThat(Percent.show("1000000")).isEqualTo("100");
        assertThat(Percent.show("remainder")).isEqualTo("remainder");
        assertThat(Percent.read("0.6")).isEqualTo("6_000");
        assertThat(Percent.read(" 0,0001 % ")).isEqualTo("1");
        assertThat(Percent.read("100")).isEqualTo("1_000_000");
        assertThat(Percent.read("remainder")).isEqualTo("remainder");
        assertThatThrownBy(() -> Percent.read("0.00001")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Percent.read("1e999999999")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theDiffShowsChangedLinesAndALittleAround() {
        assertThat(LineDiff.of("a\nb\nc\nd\ne\nf\n", "a\nb\nc\nd\nX\nf\n")).extracting(line -> line.mark() + line.text())
                .containsExactly("…", " c", " d", "-e", "+X", " f");
        assertThat(LineDiff.of("a\n", "a\n")).isEmpty();
        assertThat(LineDiff.of("", "a\n")).containsExactly(new LineDiff.Line('+', "a"));
    }

    @Test
    void histogramColumnsHaveRoundWidthsAndCountEverybody() {
        List<Charts.Bin> bins = Charts.bins(new int[] {1, 10, 11, 180, 0}, 25);
        assertThat(bins).hasSize(18).first().isEqualTo(new Charts.Bin(1, 10, 0.4));
        assertThat(bins.stream().mapToDouble(Charts.Bin::share).sum()).isEqualTo(0.8);
        assertThat(Charts.bins(new int[] {0}, 25)).isEmpty();
    }

    @Test
    void aListEditTouchesOnlyWhatChanged() {
        YamlText yaml = YamlText.of("a:\n  - x # first\n  - y # second\n");
        assertThat(StructureEditor.items(yaml, YamlPath.of(0, "a"), Set.of("y", "z")).text()).isEqualTo("a:\n  - y # second\n  - z\n");
    }

    @Test
    void onlyRatesAreShownInPercent(@TempDir Path directory) {
        assertThat(Hints.isRate(YamlPath.of(0, "rate_table", "tiers", 0, "base"))).isTrue();
        assertThat(Hints.isRate(YamlPath.of(0, "rate_table", "tiers", 0, "pity", "curve", "rates", "74"))).isTrue();
        assertThat(Hints.isRate(YamlPath.of(0, "rate_table", "distribution", "5", "branches", 0, "share"))).isTrue();
        assertThat(Hints.isRate(YamlPath.of(0, "banner", "base"))).isFalse();
        assertThat(Hints.isRate(YamlPath.of(0, "currencies", "premium", "cap"))).isFalse();
    }

    @Test
    void anotherStrategyStartsValid(@TempDir Path directory) {
        Workspace workspace = new Workspace();
        workspace.createExample(directory);
        Snapshot start = workspace.snapshot();
        Definition table = start.definition("rate_table", "limited_spark", "1").orElseThrow();
        for (String strategy : List.of("rate_up", "uniform")) {
            assertThat(workspace.edit(workspace.snapshot().revision(), table.file(), yaml -> yaml.set(table.path().then("distribution", "4"),
                    Hints.strategy(strategy, "4", "pool_standard_4", start))).problems()).as(strategy).isEmpty();
        }
    }

    /** Whatever the "Add" button makes is something the loader understands, apart from what the user still has to fill in. */
    @Test
    void newDefinitionsAreAccepted(@TempDir Path directory) {
        Workspace workspace = new Workspace();
        workspace.createExample(directory);
        Snapshot start = workspace.snapshot();
        for (String section : List.of("banner", "banner_types", "items", "categories", "currencies", "acquisition_rules", "shop",
                "reward_rules", "grant_sources", "mail_campaign", "promo_campaign", "pity_pools", "rate_table")) {
            Object value = Hints.template(section, "brand_new", start);
            Snapshot added = workspace.edit(workspace.snapshot().revision(), "shop.yaml", yaml -> yaml.addDocument(java.util.Map.of(section,
                    Definition.BY_ID.contains(section) ? java.util.Map.of("brand_new", value) : value)));
            assertThat(added.definitions(section)).extracting(Definition::id).contains("brand_new");
            assertThat(added.problems()).as("%s: %s", section, added.problems()).noneMatch(problem -> problem.message().contains("unknown key")
                    || problem.message().contains("missing required") || problem.message().contains("expected a"));
            workspace.undo();
        }
    }
}
