package org.opengacha.designer.ui;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.combobox.MultiSelectComboBox;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.opengacha.designer.yaml.YamlPath;
import org.opengacha.designer.yaml.YamlText;

/**
 * A form for any part of a file, built from what is there: a field for each value, lists that
 * grow and shrink, and the keys that can be added. Labels are the keys as the file has them.
 */
final class StructureEditor extends Div {

    private final EditSession session;
    private final String file;
    private final YamlPath root;
    private final Set<String> hidden;

    /** @param hidden keys directly under {@code root} that are shown elsewhere */
    StructureEditor(EditSession session, String file, YamlPath root, String... hidden) {
        this.session = session;
        this.file = file;
        this.root = root;
        this.hidden = Set.of(hidden);
        addClassName("og-structure");
        rebuild();
    }

    void rebuild() {
        removeAll();
        Object value = session.snapshot().value(file, root).orElse(null);
        if (value instanceof Map<?, ?> map) {
            add(mapping(root, map));
        } else {
            add(row(root, value));
        }
    }

    private void restructure(UnaryOperator<YamlText> edit) {
        session.edit(file, edit);
        rebuild();
    }

    private Component mapping(YamlPath path, Map<?, ?> map) {
        Div box = new Div();
        box.addClassName("og-map");
        map.forEach((key, value) -> {
            if (!path.equals(root) || !hidden.contains(key)) {
                box.add(row(path.then(key), value));
            }
        });
        Map<String, Object> known = Hints.keys(path, session.snapshot());
        if (!known.isEmpty() && map.keySet().containsAll(known.keySet())) {
            return box; // nothing left that the loader would accept
        }
        ComboBox<String> add = new ComboBox<>();
        add.setItems(known.keySet().stream().filter(key -> !map.containsKey(key)).toList());
        add.setAllowCustomValue(true);
        add.setPlaceholder("Add a key…");
        add.setAriaLabel("Add a key to " + (path.last() instanceof String name ? name : "this entry"));
        add.addClassName("og-add");
        add.addValueChangeListener(event -> {
            if (event.getValue() != null) {
                addKey(path, map, event.getValue(), known);
            }
        });
        add.addCustomValueSetListener(event -> addKey(path, map, event.getDetail().strip(), known));
        box.add(add);
        return box;
    }

    private void addKey(YamlPath path, Map<?, ?> map, String key, Map<String, Object> known) {
        if (key.isEmpty() || map.containsKey(key)) {
            return;
        }
        // without a hint, a new entry looks like the last one next to it, as in by_rarity or products
        Object value = known.containsKey(key) ? known.get(key)
                : map.isEmpty() || !(map.values().toArray()[map.size() - 1] instanceof Map<?, ?> last) ? "" : last;
        restructure(yaml -> yaml.set(path.then(key), value));
    }

    private Component row(YamlPath path, @Nullable Object value) {
        Div row = new Div();
        row.addClassName("og-row");
        String label = path.last() instanceof String key ? key : "#" + ((Integer) path.last() + 1);
        if (value instanceof Map<?, ?> map) {
            row.addClassName("og-nested");
            row.add(heading(label, remove(path, label)), mapping(path, map));
        } else if (value instanceof List<?> list && !list.stream().allMatch(String.class::isInstance)) {
            row.addClassName("og-nested");
            row.add(heading(label, remove(path, label)));
            for (int i = 0; i < list.size(); i++) {
                row.add(row(path.then(i), list.get(i)));
            }
            row.add(addItem(path, list));
        } else if (value instanceof List<?> list) {
            row.add(strings(path, label, Hints.strings(list)), remove(path, label));
            if (list.isEmpty()) {
                row.add(addItem(path, list));
            }
        } else {
            row.add(scalar(path, label, (String) value), remove(path, label));
        }
        return row;
    }

    private static Component heading(String label, Component remove) {
        Span name = new Span(label);
        name.addClassName("og-key");
        Div heading = new Div(name, remove);
        heading.addClassName("og-heading");
        return heading;
    }

    private Button remove(YamlPath path, String label) {
        Button remove = new Button(VaadinIcon.CLOSE_SMALL.create(), click -> restructure(yaml -> yaml.remove(path)));
        remove.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
        remove.setAriaLabel("Remove " + label);
        remove.setTooltipText("Remove " + label);
        return remove;
    }

    /** Lists of mappings grow by a copy of their last entry, which is closer than an empty one. */
    private Component addItem(YamlPath path, List<?> list) {
        Object copy = list.isEmpty() ? switch (path.last().toString()) {
            case "cost", "attachments", "reward", "rewards" -> Hints.map("currency",
                    Hints.first(Hints.ids(session.snapshot(), "currencies"), "premium"), "amount", "1");
            case "rules" -> Hints.map("when", Hints.map("rarity", "5"));
            default -> null;
        } : list.getLast();
        if (copy == null) {
            return new Span();
        }
        Button add = new Button(list.isEmpty() ? "Add an entry" : "Add a copy of the last", VaadinIcon.PLUS.create(),
                click -> restructure(yaml -> yaml.append(path, copy)));
        add.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
        return add;
    }

    private Component strings(YamlPath path, String label, List<String> values) {
        return list(session, file, path, label, values, Hints.options(path, session.snapshot()), this::rebuild);
    }

    /** A list of plain values: only the items that change are touched in the file. */
    static MultiSelectComboBox<String> list(EditSession session, String file, YamlPath path, String label, List<String> values,
            List<String> options, Runnable rebuild) {
        MultiSelectComboBox<String> field = new MultiSelectComboBox<>(label);
        Set<String> items = new LinkedHashSet<>(values);
        items.addAll(options);
        field.setItems(items);
        field.setValue(new LinkedHashSet<>(values));
        field.setAllowCustomValue(true);
        field.setAutoExpand(MultiSelectComboBox.AutoExpandMode.VERTICAL);
        field.addCustomValueSetListener(event -> {
            String typed = event.getDetail().strip();
            if (!typed.isEmpty()) {
                session.edit(file, yaml -> yaml.append(path, typed));
                rebuild.run();
            }
        });
        field.addValueChangeListener(event -> {
            if (event.isFromClient() && !session.edit(file, yaml -> items(yaml, path, event.getValue()))) {
                rebuild.run();
            }
        });
        field.setManualValidation(true);
        return session.mark(field, file, path);
    }

    static YamlText items(YamlText yaml, YamlPath path, Set<String> wanted) {
        YamlText result = yaml;
        List<String> now = new ArrayList<>(Hints.strings(yaml.get(path).orElse(null)));
        for (int i = now.size() - 1; i >= 0; i--) {
            if (!wanted.contains(now.get(i))) {
                result = result.remove(path.then(i));
                now.remove(i);
            }
        }
        for (String item : wanted) {
            if (!now.contains(item)) {
                result = result.append(path, item);
            }
        }
        return result;
    }

    private Component scalar(YamlPath path, String label, @Nullable String value) {
        if (Hints.isRate(path)) {
            return percent(session, file, path, label, value);
        }
        List<String> options = Hints.options(path, session.snapshot());
        return options.isEmpty() ? text(session, file, path, label, value) : choice(session, file, path, label, value, options);
    }

    static TextField text(EditSession session, String file, YamlPath path, String label, @Nullable String value) {
        TextField field = new TextField(label);
        field.setValue(value == null ? "" : value);
        field.setValueChangeMode(ValueChangeMode.ON_CHANGE);
        field.addValueChangeListener(event -> {
            if (event.isFromClient() && !session.edit(file, yaml -> yaml.set(path, event.getValue().strip()))) {
                field.setValue(event.getOldValue());
            }
        });
        field.setManualValidation(true);
        return session.mark(field, file, path);
    }

    /** A rate, shown in percent and written in parts per million. */
    static TextField percent(EditSession session, String file, YamlPath path, String label, @Nullable String value) {
        TextField field = new TextField(label);
        field.setValue(value == null ? "" : Percent.show(value));
        field.setSuffixComponent(new Span("%"));
        field.addValueChangeListener(event -> {
            if (event.isFromClient() && !session.edit(file, yaml -> yaml.set(path, Percent.read(event.getValue())))) {
                field.setValue(event.getOldValue());
            }
        });
        field.setManualValidation(true);
        return session.mark(field, file, path);
    }

    static ComboBox<String> choice(EditSession session, String file, YamlPath path, String label, @Nullable String value,
            List<String> options) {
        ComboBox<String> field = new ComboBox<>(label);
        Set<String> items = new LinkedHashSet<>();
        if (value != null && !value.isEmpty()) {
            items.add(value);
        }
        items.addAll(options);
        field.setItems(items);
        field.setValue(value == null || value.isEmpty() ? null : value);
        field.setAllowCustomValue(true);
        field.addCustomValueSetListener(event -> {
            if (session.edit(file, yaml -> yaml.set(path, event.getDetail().strip()))) {
                items.add(event.getDetail().strip());
                field.setItems(items);
                field.setValue(event.getDetail().strip());
            } else {
                field.setValue(value);
            }
        });
        field.addValueChangeListener(event -> {
            if (event.isFromClient() && event.getValue() != null
                    && !session.edit(file, yaml -> yaml.set(path, event.getValue()))) {
                field.setValue(event.getOldValue());
            }
        });
        field.setManualValidation(true);
        return session.mark(field, file, path);
    }
}
