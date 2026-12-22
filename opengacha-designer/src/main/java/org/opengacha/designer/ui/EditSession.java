package org.opengacha.designer.ui;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.HasValidation;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.spring.annotation.SpringComponent;
import com.vaadin.flow.spring.annotation.UIScope;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import org.opengacha.designer.workspace.Snapshot;
import org.opengacha.designer.workspace.Workspace;
import org.opengacha.designer.workspace.WorkspaceException;
import org.opengacha.designer.yaml.CannotEditException;
import org.opengacha.designer.yaml.YamlPath;
import org.opengacha.designer.yaml.YamlText;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** One browser tab's edits: what the page shows, and what to update after a change. */
@SpringComponent
@UIScope
public class EditSession {

    private static final Logger LOG = LoggerFactory.getLogger(EditSession.class);

    private final Workspace workspace;
    private @Nullable Snapshot shown;
    private Runnable layout = () -> {};
    private Runnable view = () -> {};
    private final Map<Component, Runnable> marks = new IdentityHashMap<>();

    public EditSession(Workspace workspace) {
        this.workspace = workspace;
    }

    Workspace workspace() {
        return workspace;
    }

    /** A view is about to read the latest state; {@code onChange} runs after each of its edits. */
    Snapshot show(Runnable onChange) {
        view = onChange;
        shown = workspace.snapshot();
        layout.run();
        return shown;
    }

    void layout(Runnable onChange) {
        layout = onChange;
    }

    /** The state the page shows, this page's own edits included. */
    Snapshot snapshot() {
        return shown == null ? workspace.snapshot() : shown;
    }

    /** Shows a value's problem at its field, as long as the field is on the page. */
    <C extends Component & HasValidation> C mark(C field, String file, YamlPath path) {
        Runnable update = () -> {
            String problem = snapshot().problemAt(file, path).orElse(null);
            field.setErrorMessage(problem == null ? "" : problem);
            field.setInvalid(problem != null);
        };
        field.addAttachListener(event -> {
            marks.put(field, update);
            update.run();
        });
        field.addDetachListener(event -> marks.remove(field));
        return field;
    }

    /** Edits a file. On failure it says why, and the caller has to show the old value again. */
    boolean edit(String file, UnaryOperator<YamlText> edit) {
        return change(() -> workspace.edit(snapshot().revision(), file, edit));
    }

    boolean change(Supplier<Snapshot> change) {
        try {
            shown = change.get();
        } catch (WorkspaceException e) {
            error(e.getMessage());
            refresh();
            return false;
        } catch (CannotEditException | IllegalArgumentException e) {
            error(e.getMessage());
            return false;
        }
        layout.run();
        view.run();
        List.copyOf(marks.values()).forEach(Runnable::run);
        return true;
    }

    /** Runs something that is not an edit; says why if it fails. */
    static boolean attempt(Runnable action) {
        try {
            action.run();
            return true;
        } catch (WorkspaceException | CannotEditException | IllegalArgumentException e) {
            error(e.getMessage());
        } catch (RuntimeException e) {
            LOG.warn("Failed", e);
            error("Failed: " + e);
        }
        return false;
    }

    /** Builds the page again from the latest state. */
    static void refresh() {
        UI.getCurrent().refreshCurrentRoute(true);
    }

    static void error(String message) {
        Notification notification = new Notification(message, 8000, Notification.Position.MIDDLE);
        notification.addThemeVariants(NotificationVariant.ERROR);
        notification.open();
    }

    static void info(String message) {
        Notification.show(message, 4000, Notification.Position.BOTTOM_END);
    }
}
