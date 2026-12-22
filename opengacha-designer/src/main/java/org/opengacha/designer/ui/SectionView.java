package org.opengacha.designer.ui;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEvent;
import com.vaadin.flow.router.HasDynamicTitle;
import com.vaadin.flow.router.HasUrlParameter;
import com.vaadin.flow.router.Route;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.opengacha.designer.workspace.Definition;
import org.opengacha.designer.workspace.Snapshot;
import org.opengacha.designer.yaml.YamlPath;

/** Everything of one kind, such as all banners, and a form for the selected one. */
@Route("section")
public class SectionView extends BundleView implements HasUrlParameter<String>, HasDynamicTitle {

    /** At most one per bundle, and without an ID. */
    private static final Set<String> SINGLE = Set.of("store_products", "price_catalog", "jurisdiction_policies", "drop_types");

    /** Whose versions are frozen once published, so that a change needs a new one. */
    private static final Set<String> VERSIONED = Set.of("rate_table", "reward_rules", "shop");

    private String section = "";
    private @Nullable Definition selected;
    private final Grid<Definition> grid = new Grid<>();
    private final ProblemList problems = new ProblemList(true);

    public SectionView(EditSession session) {
        super(session);
        grid.addItemClickListener(click -> Links.open(click.getItem()));
    }

    @Override
    public void setParameter(BeforeEvent event, String name) {
        section = name;
    }

    @Override
    public String getPageTitle() {
        return Links.title(section);
    }

    @Override
    void show(Snapshot snapshot, BeforeEnterEvent event) {
        add(new H2(Links.title(section)));
        TextField filter = new TextField();
        filter.setPlaceholder("Filter");
        filter.setAriaLabel("Filter");
        filter.setClearButtonVisible(true);
        filter.setValueChangeMode(ValueChangeMode.LAZY);
        filter.addValueChangeListener(change -> grid.setItems(definitions(change.getValue())));
        Button add = new Button("Add…", VaadinIcon.PLUS.create(), click -> addDialog());
        add.setEnabled(!SINGLE.contains(section) || snapshot.definitions(section).isEmpty());
        add(Html.fields(filter, add));

        grid.removeAllColumns();
        grid.addColumn(Definition::name).setHeader(Definition.BY_ID.contains(section) ? "ID" : "Name").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(definition -> Html.summary(session.snapshot().value(definition.file(), definition.path()).orElse(null)))
                .setHeader("Contents").setFlexGrow(1);
        grid.addColumn(Definition::file).setHeader("File").setAutoWidth(true).setFlexGrow(0);
        grid.addComponentColumn(definition -> {
            int count = session.snapshot().problemsOf(definition).size();
            return count == 0 ? new Span() : Html.badge(count == 1 ? "1 problem" : count + " problems", "og-worse");
        }).setAutoWidth(true).setFlexGrow(0);
        List<Definition> all = definitions("");
        grid.setItems(all);
        if (all.size() > 10) {
            grid.setHeight("22rem");
        } else {
            grid.setAllRowsVisible(true);
        }
        selected = Links.definition(snapshot, section, event.getLocation().getQueryParameters())
                .orElse(all.size() == 1 && !section.equals("rate_table") ? all.getFirst() : null);
        if (selected != null) {
            grid.select(selected);
        }
        add(grid);
        if (selected != null) {
            add(new H3(selected.name()), actions(session, selected), problems, Html.card(new StructureEditor(session, selected.file(), selected.path())));
            changed();
        }
    }

    private List<Definition> definitions(String filter) {
        String text = filter.toLowerCase(Locale.ROOT);
        return session.snapshot().definitions(section).stream()
                .filter(definition -> text.isEmpty() || (definition.name() + " " + definition.file() + " "
                        + Html.summary(session.snapshot().value(definition.file(), definition.path()).orElse(null)))
                        .toLowerCase(Locale.ROOT).contains(text))
                .toList();
    }

    /** Where it is, a new version, and removing it. */
    static Div actions(EditSession session, Definition definition) {
        Snapshot snapshot = session.snapshot();
        int line = snapshot.parsed().get(definition.file()).line(definition.path());
        Button file = new Button(definition.file() + ":" + line, VaadinIcon.FILE_TEXT.create(), click -> Links.openFile(definition.file(), line));
        Button remove = new Button("Remove", VaadinIcon.TRASH.create(), click -> {
            if (session.edit(definition.file(), yaml -> definition.path().steps().size() == 1
                    && yaml.documents().get(definition.path().document()) instanceof Map<?, ?> document && document.size() == 1
                    ? yaml.removeDocument(definition.path().document()) : yaml.remove(definition.path()))) {
                com.vaadin.flow.component.UI.getCurrent().navigate("section/" + definition.section());
            }
        });
        Div actions = Html.fields(file);
        if (VERSIONED.contains(definition.section()) && definition.version() != null) {
            int next = snapshot.definitions(definition.section()).stream().filter(other -> other.id().equals(definition.id()))
                    .mapToInt(other -> number(other.version())).max().orElse(0) + 1;
            Button version = new Button("New version " + next, VaadinIcon.COPY.create(), click -> {
                if (session.edit(definition.file(), yaml -> {
                    int added = yaml.documents().size();
                    return yaml.copySection(definition.path()).set(YamlPath.of(added, definition.section(), "version"), next);
                })) {
                    session.snapshot().definition(definition.section(), definition.id(), String.valueOf(next)).ifPresent(Links::open);
                }
            });
            version.setTooltipText("A published version never changes: copy it, and edit the copy");
            actions.add(version);
        }
        actions.add(remove);
        return actions;
    }

    private static int number(@Nullable String version) {
        return version != null && version.matches("[0-9_]{1,9}") ? Integer.parseInt(version.replace("_", "")) : 0;
    }

    private void addDialog() {
        Snapshot snapshot = session.snapshot();
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Add to " + Links.title(section).toLowerCase(Locale.ROOT));
        TextField id = new TextField("ID");
        id.setHelperText("Lower case letters, digits and _; it can't change once it is imported");
        id.setVisible(!SINGLE.contains(section));
        ComboBox<String> file = new ComboBox<>("File");
        file.setItems(snapshot.parsed().keySet().stream().sorted().toList());
        List<Definition> existing = snapshot.definitions(section);
        file.setValue(!existing.isEmpty() ? existing.getLast().file() : snapshot.parsed().keySet().stream().sorted().findFirst().orElse(null));
        if (snapshot.files().isEmpty()) {
            file.setHelperText("Add a file under Files first");
        }
        Button add = new Button("Add", click -> {
            String name = id.getValue().strip();
            if (file.getValue() == null || id.isVisible() && name.isEmpty()) {
                EditSession.error("Choose an ID and a file");
                return;
            }
            if (id.isVisible() && existing.stream().anyMatch(other -> other.id().equals(name))) {
                EditSession.error(name + " already exists");
                return;
            }
            if (add(file.getValue(), name, Hints.template(section, name, snapshot))) {
                dialog.close();
                session.snapshot().definitions(section).stream()
                        .filter(definition -> !id.isVisible() || definition.id().equals(name)).findFirst().ifPresent(Links::open);
            }
        });
        add.addThemeVariants(com.vaadin.flow.component.button.ButtonVariant.PRIMARY);
        dialog.add(new com.vaadin.flow.component.orderedlayout.VerticalLayout(id, file));
        dialog.getFooter().add(new Button("Cancel", click -> dialog.close()), add);
        dialog.open();
        id.focus();
    }

    private boolean add(String file, String id, Object value) {
        return session.edit(file, yaml -> {
            if (!Definition.BY_ID.contains(section)) {
                return yaml.addDocument(Map.of(section, value));
            }
            for (int i = 0; i < yaml.documents().size(); i++) {
                if (yaml.get(YamlPath.of(i, section)).orElse(null) instanceof Map<?, ?>) {
                    return yaml.set(YamlPath.of(i, section, id), value);
                }
            }
            return yaml.addDocument(Map.of(section, Map.of(id, value)));
        });
    }

    @Override
    void changed() {
        if (selected != null) {
            problems.show(new ArrayList<>(session.snapshot().problemsOf(selected)), session.snapshot());
        }
        grid.getDataProvider().refreshAll();
    }
}
