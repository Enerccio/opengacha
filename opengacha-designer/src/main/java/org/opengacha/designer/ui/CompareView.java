package org.opengacha.designer.ui;

import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.PityDiff;
import org.opengacha.config.disclosure.Disclosure;
import org.opengacha.designer.analysis.Setting;
import org.opengacha.designer.analysis.TableAnalysis;
import org.opengacha.designer.workspace.Snapshot;

/** Two versions of a rate table side by side, and what the change means for players' pity. */
@Route("compare")
@PageTitle("Compare rate tables")
public class CompareView extends BundleView {

    private final Div result = new Div();

    /** A table as edited, or as it is on disk. */
    private record Choice(String name, LoadedConfig config, ConfiguredTable table) {}

    public CompareView(EditSession session) {
        super(session);
        result.setWidthFull();
    }

    @Override
    void show(Snapshot snapshot, BeforeEnterEvent event) {
        add(new H2("Compare rate tables"));
        List<Choice> choices = new ArrayList<>();
        LoadedConfig config = snapshot.config();
        if (config == null || !snapshot.problems().isEmpty()) {
            add(new Paragraph("The bundle has problems. Once they are fixed, you can compare versions here."));
            return;
        }
        tables(config).forEach(table -> choices.add(new Choice(table.ref().toString(), config, table)));
        snapshot.savedConfig().ifPresent(saved -> tables(saved)
                .filter(table -> !config.rateTables().containsKey(table.ref()) || !config.rateTables().get(table.ref()).hash().equals(table.hash()))
                .forEach(table -> choices.add(new Choice(table.ref() + " as saved", saved, table))));
        Select<Choice> before = select("From", choices);
        Select<Choice> after = select("To", choices);
        // most useful first: what the unsaved edits do, then the newest version against the one before
        choices.stream().filter(choice -> choice.config() != config).findFirst().ifPresentOrElse(saved -> {
            before.setValue(saved);
            choices.stream().filter(choice -> choice.name().equals(saved.table().ref().toString())).findFirst().ifPresent(after::setValue);
        }, () -> choices.stream().filter(choice -> choice.table().table().version() > 1).findFirst().ifPresent(newer -> {
            after.setValue(newer);
            choices.stream().filter(choice -> choice.table().ref().id().equals(newer.table().ref().id()) && choice != newer)
                    .max(Comparator.comparingInt(choice -> choice.table().table().version())).ifPresent(before::setValue);
        }));
        before.addValueChangeListener(change -> compare(before.getValue(), after.getValue()));
        after.addValueChangeListener(change -> compare(before.getValue(), after.getValue()));
        add(Html.fields(before, after), result);
        compare(before.getValue(), after.getValue());
    }

    private static java.util.stream.Stream<ConfiguredTable> tables(LoadedConfig config) {
        return config.rateTables().values().stream().sorted(Comparator.comparing((ConfiguredTable table) -> table.ref().id())
                .thenComparing(table -> table.ref().version(), Comparator.reverseOrder()));
    }

    private static Select<Choice> select(String label, List<Choice> choices) {
        Select<Choice> select = new Select<>();
        select.setLabel(label);
        select.setItems(choices);
        select.setItemLabelGenerator(Choice::name);
        select.addClassName("og-wide");
        return select;
    }

    private void compare(@Nullable Choice before, @Nullable Choice after) {
        result.removeAll();
        if (before == null || after == null) {
            result.add(new Paragraph("Choose two versions."));
            return;
        }
        EditSession.attempt(() -> {
            PityDiff diff = PityDiff.compare(before.table().table(), after.table().table());
            result.add(new H3("Changes to pity and rates"));
            if (diff.changes().isEmpty()) {
                result.add(new Paragraph("None."));
            }
            diff.changes().forEach(change -> {
                Span badge = switch (change.impact()) {
                    case UNFAVOURABLE -> Html.badge("Worse", "og-worse");
                    case FAVOURABLE -> Html.badge("Better", "og-better");
                    default -> Html.badge("Neutral", "og-neutral");
                };
                result.add(new Div(badge, new Span(" " + change.where() + " " + change.description())));
            });
            if (diff.requiresConfirmation()) {
                result.add(Html.muted("Publishing this over the other version needs a confirmation, because it is worse for players."));
            }
            CompletableFuture<Disclosure> other = CompletableFuture.supplyAsync(() -> disclosure(before));
            Disclosure right = disclosure(after);
            Disclosure left = other.join();
            List<List<String>> rows = new ArrayList<>();
            TreeSet<Integer> rarities = new TreeSet<>(Comparator.reverseOrder());
            left.tiers().forEach(tier -> rarities.add(tier.rarity()));
            right.tiers().forEach(tier -> rarities.add(tier.rarity()));
            for (int rarity : rarities) {
                row(rows, rarity + "★ base rate", left, right, odds -> tier(odds, rarity, tier -> Percent.of(tier.basePpm()) + " %"));
                row(rows, rarity + "★ with pity", left, right, odds -> tier(odds, rarity, tier -> Percent.of(tier.consolidatedPpm()) + " %"));
                row(rows, rarity + "★ certain on pull", left, right,
                        odds -> tier(odds, rarity, tier -> tier.hardPity() == null ? "–" : tier.hardPity().toString()));
                row(rows, rarity + "★ featured share", left, right, odds -> tier(odds, rarity,
                        tier -> tier.featuredSharePpm() == null ? "–" : Percent.of(tier.featuredSharePpm()) + " %"));
            }
            row(rows, "Pulls to a featured item, average", left, right, odds -> featured(odds, found -> found.expectedPulls().toPlainString()));
            row(rows, "90 % of players by", left, right, odds -> featured(odds, found -> String.valueOf(found.p90())));
            row(rows, "At worst", left, right, odds -> featured(odds, found -> found.worstCase() == null ? "never certain"
                    : found.worstCase().toString()));
            result.add(new H3("Figures"), Html.table(Html.cells("", before.name(), after.name(), ""), rows));
        });
    }

    private static Disclosure disclosure(Choice choice) {
        return TableAnalysis.of(choice.config(), choice.table(), Setting.of(choice.config(), choice.table()).getFirst()).disclosure();
    }

    private static String tier(Disclosure odds, int rarity, Function<Disclosure.TierOdds, String> value) {
        return odds.tiers().stream().filter(tier -> tier.rarity() == rarity).findFirst().map(value).orElse("–");
    }

    private static String featured(Disclosure odds, Function<Disclosure.FeaturedOdds, String> value) {
        return odds.featured() == null ? "–" : value.apply(odds.featured());
    }

    private static void row(List<List<String>> rows, String name, Disclosure left, Disclosure right, Function<Disclosure, String> value) {
        String before = value.apply(left);
        String after = value.apply(right);
        if (!before.equals("–") || !after.equals("–")) {
            rows.add(Html.cells(name, before, after, before.equals(after) ? "" : "changed"));
        }
    }

    @Override
    void changed() {}
}
