package org.opengacha.designer.ui;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.details.Details;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.markdown.Markdown;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.tabs.TabSheet;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.ConfiguredTable;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.VersionRef;
import org.opengacha.config.disclosure.Disclosure;
import org.opengacha.config.disclosure.DisclosureRenderer;
import org.opengacha.designer.analysis.Setting;
import org.opengacha.designer.analysis.TableAnalysis;
import org.opengacha.designer.workspace.Definition;
import org.opengacha.designer.workspace.Snapshot;

/** One version of a rate table: its form, the odds page it leads to, a simulation, and what it costs and gives. */
@Route("rate-table")
@PageTitle("Rate table")
public class RateTableView extends BundleView {

    private final ProblemList problems = new ProblemList(true);
    private @Nullable Definition table;
    private @Nullable RateTableForm form;
    private @Nullable Setting setting;
    private final List<Tab> tabs = new ArrayList<>();

    /** A tab that is filled when it is looked at, and again after an edit. */
    private final class Tab extends Div {

        private final Function<TableAnalysis, Component> content;
        private long filledAt = -1;

        Tab(Function<TableAnalysis, Component> content) {
            this.content = content;
            setWidthFull();
        }

        void fill() {
            if (filledAt == session.snapshot().revision()) {
                return;
            }
            filledAt = session.snapshot().revision();
            removeAll();
            LoadedConfig config = session.snapshot().config();
            ConfiguredTable loaded = config == null || table == null ? null : loaded(config, table);
            if (loaded == null || !session.snapshot().problems().isEmpty()) {
                add(new Paragraph("The bundle has problems. Once they are fixed, this shows the figures."));
                return;
            }
            List<Setting> settings = Setting.of(config, loaded);
            Setting chosen = settings.stream().filter(other -> setting != null && other.name().equals(setting.name())).findFirst()
                    .orElse(settings.getFirst());
            Select<Setting> select = new Select<>();
            select.setLabel("Pulled on");
            select.setItems(settings);
            select.setItemLabelGenerator(Setting::name);
            select.setValue(chosen);
            select.setWidth("28rem");
            select.setMaxWidth("100%");
            select.addValueChangeListener(event -> {
                setting = event.getValue();
                tabs.forEach(tab -> tab.filledAt = -1);
                fill();
            });
            add(select);
            EditSession.attempt(() -> add(content.apply(TableAnalysis.of(config, loaded, chosen))));
        }
    }

    public RateTableView(EditSession session) {
        super(session);
    }

    static @Nullable ConfiguredTable loaded(LoadedConfig config, Definition definition) {
        String version = definition.version() == null ? "" : definition.version().replace("_", "");
        return version.matches("[0-9]{1,9}") ? config.rateTables().get(new VersionRef(definition.id(), Integer.parseInt(version))) : null;
    }

    @Override
    void show(Snapshot snapshot, BeforeEnterEvent event) {
        tabs.clear();
        table = Links.definition(snapshot, "rate_table", event.getLocation().getQueryParameters()).orElse(null);
        if (table == null) {
            form = null;
            add(new H2("Rate table"), new Paragraph("There is no such rate table in the bundle."));
            return;
        }
        form = new RateTableForm(session, table);
        TabSheet sheet = new TabSheet();
        sheet.setWidthFull();
        sheet.add("Rates", form);
        tab(sheet, "Odds page", this::odds);
        tab(sheet, "Simulation", this::simulation);
        tab(sheet, "Economy", this::economy);
        sheet.addSelectedChangeListener(change -> fillSelected(sheet));
        add(new H2(table.name()), SectionView.actions(session, table), problems, sheet);
        changed();
    }

    private void tab(TabSheet sheet, String label, Function<TableAnalysis, Component> content) {
        Tab tab = new Tab(content);
        tabs.add(tab);
        sheet.add(label, tab);
    }

    private void fillSelected(TabSheet sheet) {
        if (sheet.getSelectedIndex() > 0) {
            tabs.get(sheet.getSelectedIndex() - 1).fill();
        }
    }

    @Override
    void changed() {
        if (table != null && form != null) {
            problems.show(session.snapshot().problemsOf(table), session.snapshot());
            form.update();
        }
    }

    private Component odds(TableAnalysis analysis) {
        Div page = new Div(Html.muted("What players see. The server computes it with its own opengacha.gacha.disclosure-funding."),
                Html.card(new Markdown(DisclosureRenderer.markdown(analysis.disclosure()))));
        page.setWidthFull();
        return page;
    }

    private static String certain(@Nullable Integer worst) {
        return worst == null ? "never certain" : String.valueOf(worst);
    }

    private Component simulation(TableAnalysis analysis) {
        Set<ItemId> featured = analysis.featured();
        if (featured.isEmpty()) {
            return new Paragraph("The highest tier has no featured item to pull for.");
        }
        ComboBox<ItemId> wanted = new ComboBox<>("Players want");
        wanted.setItems(new LinkedHashSet<>(featured));
        wanted.setItemLabelGenerator(ItemId::value);
        wanted.setPlaceholder("any featured item");
        wanted.setClearButtonVisible(true);
        IntegerField players = number("Players", 10_000);
        Integer worst = analysis.disclosure().featured() == null ? null : analysis.disclosure().featured().worstCase();
        IntegerField pulls = number("Pulls each", worst == null ? 1_000 : Math.min(2_000, worst * Math.max(1, featured.size())));
        IntegerField seed = number("Seed", 1);
        seed.setMin(0);
        Div result = new Div();
        result.setWidthFull();
        Button run = new Button("Simulate");
        run.addThemeVariants(ButtonVariant.PRIMARY);
        run.setDisableOnClick(true);
        run.addClickListener(click -> {
            try {
                result.removeAll();
                EditSession.attempt(() -> {
                    if (players.getValue() == null || pulls.getValue() == null || seed.getValue() == null) {
                        throw new IllegalArgumentException("Fill in players, pulls and seed");
                    }
                    result.add(result(analysis.simulate(wanted.getValue(), players.getValue(), pulls.getValue(), seed.getValue())));
                });
            } finally {
                run.setEnabled(true);
            }
        });
        Disclosure.FeaturedOdds odds = analysis.disclosure().featured();
        Div page = new Div();
        page.setWidthFull();
        if (odds != null) {
            page.add(new H3("Pulls to a featured item"), Html.tiles(Html.tile("Average", odds.expectedPulls().toPlainString()),
                    Html.tile("Half of players by", String.valueOf(odds.median())), Html.tile("90 % by", String.valueOf(odds.p90())),
                    Html.tile("99 % by", String.valueOf(odds.p99())), Html.tile("At worst", certain(odds.worstCase()))));
        }
        page.add(new H3("Simulated players"), Html.fields(wanted, players, pulls, seed, run), result);
        return page;
    }

    private static IntegerField number(String label, int value) {
        IntegerField field = new IntegerField(label);
        field.setValue(value);
        field.setMin(1);
        return field;
    }

    private static Component result(TableAnalysis.Simulation simulation) {
        Div page = new Div();
        page.setWidthFull();
        var report = simulation.report();
        if (simulation.mean().isEmpty()) {
            return new Paragraph("Nobody got it within these pulls.");
        }
        Div tiles = Html.tiles(Html.tile("Average", Html.decimal(simulation.mean().getAsDouble())),
                Html.tile("Half of players by", String.valueOf(report.pullsToGoalPercentile(0.5))),
                Html.tile("90 % by", String.valueOf(report.pullsToGoalPercentile(0.9))),
                Html.tile("99 % by", String.valueOf(report.pullsToGoalPercentile(0.99))));
        simulation.meanWithSpark().ifPresent(mean -> tiles.add(
                Html.tile("Average with the spark at " + simulation.spark().getAsInt(), Html.decimal(mean))));
        if (report.neverReachedGoal() > 0) {
            tiles.add(Html.tile("Didn't get it", Charts.percent(report.neverReachedGoal())));
        }
        List<Charts.Bin> bins = Charts.bins(report.pullsToGoal(), 25);
        Details table = new Details("As a table", Html.table(Html.cells("Pulls needed", "Players"),
                bins.stream().map(bin -> Html.cells(Charts.range(bin), Charts.percent(bin.share()))).toList()));
        page.add(tiles, Html.muted("Share of players by pulls needed"), Charts.histogram(bins, simulation.spark()), table);
        return page;
    }

    private Component economy(TableAnalysis analysis) {
        Div page = new Div();
        page.setWidthFull();
        Setting on = analysis.setting();
        Disclosure.FeaturedOdds odds = analysis.disclosure().featured();
        if (odds != null && on.cost() != null) {
            long cost = on.cost().amount();
            String currency = on.cost().currency().value();
            Integer worst = odds.worstCase();
            page.add(new H3("Cost of a featured item, in " + currency), Html.tiles(
                    Html.tile("On average", Html.decimal(odds.expectedPulls().doubleValue() * cost)),
                    Html.tile("At worst", worst == null ? "no limit" : Html.decimal((double) worst * cost))));
            analysis.spark().ifPresent(spark -> page.add(Html.muted("The spark after " + spark + " pulls costs "
                    + Html.decimal((double) spark * cost) + (worst != null && spark >= worst ? ", which is no less than the worst case." : "."))));
        }
        List<TableAnalysis.Profile> profiles = analysis.profiles();
        Set<CurrencyId> currencies = new LinkedHashSet<>();
        profiles.forEach(profile -> currencies.addAll(profile.currencyPerPull().keySet()));
        if (!currencies.isEmpty()) {
            List<String> header = new ArrayList<>(List.of("Account"));
            currencies.forEach(currency -> header.add(currency.value()));
            page.add(new H3("What a pull gives back on average"), Html.table(header, profiles.stream().map(profile -> {
                List<String> row = new ArrayList<>(List.of(profile.name()));
                currencies.forEach(currency -> row.add(String.format(java.util.Locale.ROOT, "%.3f",
                        profile.currencyPerPull().getOrDefault(currency, 0.0))));
                return row;
            }).toList()), Html.muted("Pull rewards, plus what duplicates turn into. Caps are not taken into account."));
        }
        List<TableAnalysis.Reach> offers = analysis.offers();
        if (!offers.isEmpty()) {
            page.add(new H3("What pulls pay for in shops"), Html.table(Html.cells("Shop", "Offer", "Price", "Pulls needed"),
                    offers.stream().map(reach -> Html.cells(reach.shop().id() + " v" + reach.shop().version(),
                            reach.offer().id() + (reach.featured() ? " (featured item)" : ""),
                            reach.offer().price().amount() + " " + reach.offer().price().currency(), String.valueOf(reach.pulls()))).toList()),
                    Html.muted("From pull rewards alone, for an account without duplicates."));
        }
        if (page.getComponentCount() == 0) {
            page.add(new Paragraph("Pulling costs nothing and gives nothing back here."));
        }
        return page;
    }
}
