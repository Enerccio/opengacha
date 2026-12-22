package org.opengacha.designer.ui;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Pre;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.function.Consumer;
import org.opengacha.designer.workspace.Snapshot;
import org.opengacha.designer.workspace.Workspace;

/** The bundle's files as text, what is wrong with them, and what saving would change. */
@Route("")
@PageTitle("Files and problems")
public class FilesView extends BundleView {

    private final ProblemList problems = new ProblemList(false);
    private final Span allGood = new Span("The bundle can be imported.");
    private final Pre diff = new Pre();
    private final Select<String> file = new Select<>();
    private final TextArea text = new TextArea();

    public FilesView(EditSession session) {
        super(session);
        diff.addClassName("og-diff");
        allGood.addClassName("og-good");
        file.addValueChangeListener(change -> showText());
        add(new H2("Open a bundle"),
                Html.muted("The designer edits the YAML files in one directory, such as a checkout of your configuration."),
                opener(true));
    }

    private VerticalLayout opener(boolean example) {
        TextField directory = new TextField("Directory on this computer");
        directory.setWidth("32rem");
        directory.setMaxWidth("100%");
        Workspace workspace = session.workspace();
        Button open = new Button("Open", click -> open(directory.getValue(), workspace::open));
        open.addThemeVariants(ButtonVariant.PRIMARY);
        HorizontalLayout buttons = new HorizontalLayout(open);
        if (example) {
            Button create = new Button("Create the example bundle there", click -> open(directory.getValue(), workspace::createExample));
            create.setTooltipText("Only in a new or empty directory");
            buttons.add(create);
        }
        VerticalLayout opener = new VerticalLayout(directory, buttons);
        opener.setPadding(false);
        return opener;
    }

    private static void open(String directory, Consumer<Path> how) {
        String home = System.getProperty("user.home");
        String typed = directory.strip();
        if (EditSession.attempt(() -> {
            Path path;
            try {
                path = Path.of(typed.equals("~") || typed.startsWith("~/") ? home + typed.substring(1) : typed);
            } catch (InvalidPathException e) {
                throw new IllegalArgumentException("That is not a path");
            }
            if (!path.isAbsolute()) {
                throw new IllegalArgumentException("Give the full path, such as " + Path.of(home, "game-config"));
            }
            how.accept(path);
        })) {
            EditSession.refresh();
        }
    }

    @Override
    void show(Snapshot snapshot, BeforeEnterEvent event) {
        String wanted = event.getLocation().getQueryParameters().getSingleParameter("file").orElse("");
        int line = event.getLocation().getQueryParameters().getSingleParameter("line").filter(value -> value.matches("[0-9]{1,7}"))
                .map(Integer::parseInt).orElse(0);
        add(new H2("Files and problems"), Html.muted(snapshot.directory().toString()));
        if (session.workspace().changedOnDisk()) {
            Button reload = new Button("Reload", click -> {
                if (EditSession.attempt(session.workspace()::reload)) {
                    EditSession.refresh();
                }
            });
            add(Html.card(new Span("The files on disk have changed since they were opened. Reloading drops unsaved edits. "), reload));
        }
        add(allGood, problems, new H3("Edit as text"));

        file.setItems(snapshot.files().keySet());
        file.setLabel("File");
        file.setItemLabelGenerator(name -> session.snapshot().changed(name) ? name + " (unsaved)" : name);
        TextField name = new TextField("New file");
        name.setPlaceholder("name.yaml");
        Button add = new Button("Add", click -> {
            String added = name.getValue().strip();
            if (session.change(() -> session.workspace().addFile(session.snapshot().revision(), added))) {
                Links.openFile(added, 1);
            }
        });
        Button apply = new Button("Apply", click -> {
            if (file.getValue() != null) {
                session.change(() -> session.workspace().replace(session.snapshot().revision(), file.getValue(), text.getValue()));
            }
        });
        apply.addThemeVariants(ButtonVariant.PRIMARY);
        apply.setTooltipText("Checks the text; Save writes it to disk");
        text.setWidthFull();
        text.setHeight("28rem");
        text.addClassName("og-text");
        text.setAriaLabel("The file's text");
        text.getElement().setAttribute("spellcheck", "false");
        add(Html.fields(file, apply, name, add), text);
        if (!snapshot.files().isEmpty()) {
            file.setValue(snapshot.files().containsKey(wanted) ? wanted : snapshot.files().firstKey());
        }
        if (line > 0) {
            text.getElement().executeJs("""
                    // later, because the router scrolls to the top once the page is there
                    setTimeout(() => {
                        const area = this.inputElement, lines = area.value.split('\\n');
                        const from = lines.slice(0, $0 - 1).join('\\n').length + ($0 > 1 ? 1 : 0);
                        area.focus({preventScroll: true});
                        area.setSelectionRange(from, from + (lines[$0 - 1] || '').length);
                        this.shadowRoot.querySelector('[part="input-field"]').scrollTop =
                                Math.max(0, ($0 - 6) * parseFloat(getComputedStyle(area).lineHeight));
                    }, 200);
                    """, line);
        }
        add(new H3("What saving changes"), diff, new H3("Another bundle"),
                Html.muted("Opening another directory drops unsaved edits."), opener(true));
        changed();
    }

    private void showText() {
        text.setValue(file.getValue() == null ? "" : session.snapshot().files().getOrDefault(file.getValue(), ""));
    }

    @Override
    void changed() {
        Snapshot snapshot = session.snapshot();
        problems.show(snapshot.problems(), snapshot);
        allGood.setVisible(snapshot.problems().isEmpty());
        diff.removeAll();
        for (String name : snapshot.changedFiles()) {
            diff.add(new Div(new Span(name)));
            LineDiff.of(snapshot.saved().getOrDefault(name, ""), snapshot.files().get(name)).forEach(line -> {
                Div row = new Div();
                row.setText(line.mark() + " " + line.text());
                row.addClassName(line.mark() == '+' ? "og-plus" : line.mark() == '-' ? "og-minus" : "og-same");
                diff.add(row);
            });
        }
        if (snapshot.changedFiles().isEmpty()) {
            diff.setText("Nothing: everything is saved.");
        }
    }
}
