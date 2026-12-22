package org.opengacha.designer.ui;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H4;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.TextField;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.value.Ppm;
import org.opengacha.config.VersionRef;
import org.opengacha.designer.analysis.TableAnalysis;
import org.opengacha.designer.workspace.Definition;
import org.opengacha.designer.workspace.Snapshot;
import org.opengacha.designer.yaml.YamlPath;
import org.opengacha.designer.yaml.YamlText;

/** A rate table's tiers: rates in percent with their running total, pity with its curve, and what each tier gives. */
final class RateTableForm extends Div {

    private static final List<String> TIER_KEYS = List.of("rarity", "base", "pity", "resets");

    private final EditSession session;
    private final Definition table;
    private final YamlPath tiers;
    private final Span total = new Span();
    private final Map<Integer, Div> curves = new LinkedHashMap<>();
    private final Map<Integer, Span> remainders = new LinkedHashMap<>();

    RateTableForm(EditSession session, Definition table) {
        this.session = session;
        this.table = table;
        this.tiers = table.path().then("tiers");
        setWidthFull();
        rebuild();
    }

    private Snapshot snapshot() {
        return session.snapshot();
    }

    private @Nullable Object value(YamlPath path) {
        return snapshot().value(table.file(), path).orElse(null);
    }

    private @Nullable String text(YamlPath path) {
        return value(path) instanceof String text ? text : null;
    }

    private void restructure(UnaryOperator<YamlText> edit) {
        session.edit(table.file(), edit);
        rebuild();
    }

    void rebuild() {
        removeAll();
        curves.clear();
        remainders.clear();
        add(Html.card(new StructureEditor(session, table.file(), table.path(), "id", "version", "tiers", "distribution")), total);
        if (value(tiers) instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                add(list.get(i) instanceof Map<?, ?> tier ? tier(i, tier)
                        : Html.card(new StructureEditor(session, table.file(), tiers.then(i))));
            }
        }
        TextField rarity = new TextField();
        rarity.setPlaceholder("Rarity");
        rarity.setAriaLabel("Rarity of the new tier");
        Button add = new Button("Add a tier", VaadinIcon.PLUS.create(), click -> addTier(rarity.getValue().strip()));
        add(Html.fields(rarity, add));
        update();
    }

    private Div tier(int index, Map<?, ?> tier) {
        YamlPath path = tiers.then(index);
        String rarity = tier.get("rarity") instanceof String text ? text : "?";
        List<String> counters = Hints.counters(snapshot(), text(table.path().then("pity_pool")));
        Button remove = new Button("Remove tier", click -> restructure(yaml -> {
            YamlText without = yaml.remove(path);
            YamlPath gives = table.path().then("distribution", rarity);
            return without.get(gives).isPresent() ? without.remove(gives) : without;
        }));
        remove.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
        Div heading = new Div(new H4(rarity + "★"), remove);
        heading.addClassName("og-heading");

        Div fields = Html.fields();
        if ("remainder".equals(tier.get("base"))) {
            Span rest = new Span();
            remainders.put(index, rest);
            Button fixed = new Button("Give it a rate of its own", click -> restructure(yaml -> yaml.set(path.then("base"), "10_000")));
            fixed.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
            fields.add(rest, fixed);
        } else {
            fields.add(StructureEditor.percent(session, table.file(), path.then("base"), "Base rate", text(path.then("base"))));
        }
        if (tier.get("pity") instanceof Map<?, ?> pity) {
            YamlPath at = path.then("pity");
            fields.add(StructureEditor.choice(session, table.file(), at.then("counter"), "Pity counter", text(at.then("counter")), counters));
            fields.add(optional(at.then("hard"), "Certain on pull", pity.get("hard")));
            Object curve = pity.get("curve");
            String type = curve instanceof Map<?, ?> map && map.get("type") instanceof String text ? text : "none";
            Select<String> soft = new Select<>();
            soft.setLabel("Soft pity");
            soft.setItems("none", "linear", "table");
            soft.setValue(List.of("linear", "table").contains(type) ? type : "none");
            soft.addValueChangeListener(event -> {
                if (event.isFromClient()) {
                    restructure(yaml -> switch (event.getValue()) {
                        case "linear" -> yaml.set(at.then("curve"), Hints.map("type", "linear", "start", "74", "step", "60_000"));
                        case "table" -> yaml.set(at.then("curve"), Hints.map("type", "table", "rates", Hints.map("74", "66_000")));
                        default -> yaml.get(at.then("curve")).isPresent() ? yaml.remove(at.then("curve")) : yaml;
                    });
                }
            });
            fields.add(soft);
            if (type.equals("linear")) {
                fields.add(StructureEditor.text(session, table.file(), at.then("curve", "start"), "From pull", text(at.then("curve", "start"))));
                fields.add(StructureEditor.percent(session, table.file(), at.then("curve", "step"), "More each pull", text(at.then("curve", "step"))));
            }
            Button without = new Button("Remove pity", click -> restructure(yaml -> yaml.remove(at)));
            without.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
            fields.add(without);
        } else if (!"remainder".equals(tier.get("base"))) {
            Button pity = new Button("Add pity", click -> restructure(yaml ->
                    yaml.set(path.then("pity"), Hints.map("counter", Hints.first(counters, "counter"), "hard", "90"))));
            pity.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
            fields.add(pity);
        }
        if (tier.containsKey("resets") || tier.get("pity") != null) {
            var resets = StructureEditor.list(session, table.file(), path.then("resets"), "A hit sets to 0", Hints.strings(tier.get("resets")),
                    counters, this::rebuild);
            resets.addClassName("og-wide");
            fields.add(resets);
        }
        Div card = Html.card(heading, fields);
        if (tier.get("pity") instanceof Map<?, ?> pity && pity.get("curve") instanceof Map<?, ?> curve && "table".equals(curve.get("type"))) {
            card.add(Html.muted("Rate from each pull on"), new StructureEditor(session, table.file(), path.then("pity", "curve", "rates")));
        }
        if (!TIER_KEYS.containsAll(tier.keySet())) {
            card.add(new StructureEditor(session, table.file(), path, TIER_KEYS.toArray(String[]::new)));
        }
        Div curve = new Div();
        curves.put(index, curve);
        card.add(curve, gives(rarity));
        card.getStyle().set("margin-top", "0.75rem");
        return card;
    }

    /** An optional number: clearing the field removes the key. */
    private TextField optional(YamlPath path, String label, @Nullable Object value) {
        TextField field = new TextField(label);
        field.setValue(value instanceof String text ? text : "");
        field.addValueChangeListener(event -> {
            String typed = event.getValue().strip();
            if (event.isFromClient() && !session.edit(table.file(), yaml -> !typed.isEmpty() ? yaml.set(path, typed)
                    : yaml.get(path).isPresent() ? yaml.remove(path) : yaml)) {
                field.setValue(event.getOldValue());
            }
        });
        field.setManualValidation(true);
        return session.mark(field, table.file(), path);
    }

    /** What a hit on the tier gives. */
    private Div gives(String rarity) {
        YamlPath path = table.path().then("distribution", rarity);
        Object now = value(path);
        String strategy = now instanceof Map<?, ?> map && map.get("strategy") instanceof String text ? text : null;
        Select<String> select = new Select<>();
        select.setLabel("A hit gives");
        select.setItems("uniform", "rate_up", "targeted", "split");
        select.setItemLabelGenerator(name -> switch (name) {
            case "uniform" -> "any item of a pool";
            case "rate_up" -> "a featured item, or one of a pool";
            case "targeted" -> "a featured item the player chooses";
            case "split" -> "one of several branches";
            default -> name;
        });
        select.setValue(strategy);
        select.setWidth("20rem");
        select.addValueChangeListener(event -> {
            if (event.isFromClient() && event.getValue() != null) {
                restructure(yaml -> yaml.set(path, Hints.strategy(event.getValue(), rarity, pool(now), snapshot())));
            }
        });
        Div gives = new Div(select);
        if (now != null) {
            gives.add(new StructureEditor(session, table.file(), path, "strategy"));
        }
        return gives;
    }

    /** The first pool a distribution draws from, to keep when its strategy changes. */
    private String pool(@Nullable Object distribution) {
        if (distribution instanceof Map<?, ?> map) {
            for (String key : List.of("pool", "off_rate", "inner")) {
                if (map.get(key) instanceof Map<?, ?> found) {
                    return found.get("ref") instanceof String ref ? ref : pool(found);
                }
            }
        }
        return Hints.first(Hints.ids(snapshot(), "pools"), "pool");
    }

    private void addTier(String rarity) {
        if (!rarity.matches("[0-9]{1,4}")) {
            EditSession.error("A rarity is a whole number, such as 4");
            return;
        }
        List<?> now = value(tiers) instanceof List<?> list ? list : List.of();
        int at = 0; // tiers go from the highest rarity down
        for (Object tier : now) {
            if (tier instanceof Map<?, ?> map && map.get("rarity") instanceof String other && other.matches("[0-9]{1,4}")) {
                int difference = Integer.parseInt(other) - Integer.parseInt(rarity);
                if (difference == 0) {
                    EditSession.error("There already is a tier " + rarity);
                    return;
                }
                if (difference > 0) {
                    at++;
                }
            }
        }
        int index = at;
        boolean last = index == now.size();
        restructure(yaml -> yaml.insert(tiers, index, Hints.map("rarity", rarity, "base", last && now.isEmpty() ? "remainder" : "10_000"))
                .set(table.path().then("distribution", rarity), Hints.uniform(Hints.first(Hints.ids(snapshot(), "pools"), "pool"))));
    }

    /** After an edit: the total and the curves. */
    void update() {
        long sum = 0;
        List<String> parts = new ArrayList<>();
        List<?> list = value(tiers) instanceof List<?> found ? found : List.of();
        for (Object item : list) {
            if (item instanceof Map<?, ?> tier && tier.get("base") instanceof String base && base.matches("[0-9_]{1,12}")) {
                long ppm = Long.parseLong("0" + base.replace("_", ""));
                sum += ppm;
                parts.add(tier.get("rarity") + "★ " + Percent.of(ppm) + " %");
            }
        }
        long rest = Ppm.SCALE - sum;
        total.setText(String.join(" + ", parts) + (rest >= 0 ? ", which leaves " + Percent.of(rest) + " % for the lowest tier"
                : " is more than 100 %"));
        total.setClassName(rest >= 0 ? "og-muted" : "og-bad");
        remainders.values().forEach(span -> span.setText("The rest: " + Percent.of(Math.max(0, rest)) + " % without pity"));

        var config = snapshot().config();
        String version = table.version() == null ? "" : table.version().replace("_", "");
        var loaded = config == null || !version.matches("[0-9]{1,9}") ? null
                : config.rateTables().get(new VersionRef(table.id(), Integer.parseInt(version)));
        curves.forEach((index, div) -> {
            div.removeAll();
            if (loaded != null && index < loaded.table().tiers().size()) {
                List<Ppm> curve = TableAnalysis.pityCurve(loaded.table(), loaded.table().tiers().get(index).rarity());
                if (!curve.isEmpty()) {
                    div.add(Html.muted("Chance on each pull since the last hit"), Charts.pity(curve));
                }
            }
        });
    }
}
