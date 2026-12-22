package org.opengacha.designer.ui;

import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import org.opengacha.designer.workspace.Snapshot;

/** A page about the open bundle; without one, the first page asks for it. */
abstract class BundleView extends VerticalLayout implements BeforeEnterObserver {

    final transient EditSession session;

    BundleView(EditSession session) {
        this.session = session;
    }

    @Override
    public final void beforeEnter(BeforeEnterEvent event) {
        if (session.workspace().current().isEmpty()) {
            if (!(this instanceof FilesView)) {
                event.rerouteTo(FilesView.class);
            }
            return;
        }
        removeAll();
        show(session.show(this::changed), event);
    }

    /** Builds the page. */
    abstract void show(Snapshot snapshot, BeforeEnterEvent event);

    /** After each edit on this page: updates what depends on the values, but not the fields. */
    abstract void changed();
}
