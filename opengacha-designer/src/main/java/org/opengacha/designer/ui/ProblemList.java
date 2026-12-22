package org.opengacha.designer.ui;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import java.util.List;
import org.opengacha.config.Problem;
import org.opengacha.designer.workspace.Snapshot;

/** Problems, each with a button to where it is. */
final class ProblemList extends Div {

    private static final int MOST = 50;

    private final boolean toText;

    /** @param toText whether the buttons lead to the line in the file, for a page that already shows the form */
    ProblemList(boolean toText) {
        this.toText = toText;
        setWidthFull();
    }

    void show(List<Problem> problems, Snapshot snapshot) {
        removeAll();
        problems.stream().limit(MOST).forEach(problem -> {
            Button open = new Button(problem.location().file() + ":" + problem.location().line(), click -> {
                if (toText) {
                    Links.openFile(problem.location().file(), problem.location().line());
                } else {
                    Links.open(problem, snapshot);
                }
            });
            open.addThemeVariants(ButtonVariant.TERTIARY, ButtonVariant.SMALL);
            Span text = new Span((problem.path().isEmpty() ? "" : problem.path() + ": ") + problem.message());
            Div row = new Div(Html.badge("Problem", "og-worse"), open, text);
            add(row);
        });
        if (problems.size() > MOST) {
            add(Html.muted("and " + (problems.size() - MOST) + " more"));
        }
        setVisible(!problems.isEmpty());
    }
}
