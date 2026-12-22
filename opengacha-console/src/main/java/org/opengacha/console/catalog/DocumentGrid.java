package org.opengacha.console.catalog;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.spring.security.AuthenticationContext;
import java.util.List;
import java.util.function.Consumer;
import org.jooq.DSLContext;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.VersionSummary;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.catalog.VersionState;
import org.opengacha.config.VersionedDocument.Kind;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.persistence.TransactionRunner;

/** The versions of one kind of document, with approve, reject and publish for admins. */
class DocumentGrid extends LifecycleGrid {

    private final TransactionRunner transactions;
    private final CatalogOverview overview;
    private final CatalogDocuments documents;
    private final AuthenticationContext authentication;
    private final Kind kind;
    private final Runnable changed;

    DocumentGrid(TransactionRunner transactions, CatalogOverview overview, CatalogDocuments documents,
            AuthenticationContext authentication, Kind kind, Runnable changed) {
        super(true);
        this.transactions = transactions;
        this.overview = overview;
        this.documents = documents;
        this.authentication = authentication;
        this.kind = kind;
        this.changed = changed;
        if (authentication.hasRole(Roles.ADMIN)) {
            addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFrozenToEnd(true);
        }
        refresh();
    }

    private void refresh() {
        List<VersionSummary> versions = transactions.inTransaction(dsl -> overview.documents(dsl, kind.name()));
        setItems(versions);
        recalculateColumnWidths();
    }

    private HorizontalLayout actions(VersionSummary row) {
        VersionState state = VersionState.valueOf(row.state());
        String name = kind.label() + " v" + row.version();
        HorizontalLayout actions = new HorizontalLayout();
        if (state == VersionState.DRAFT) {
            actions.add(new Button("Approve", click -> act(dsl -> documents.approve(dsl, kind, row.version(), Actions.actor(authentication)),
                    "Approved " + name)));
        }
        if (state == VersionState.APPROVED) {
            actions.add(new Button("Reject", click -> act(dsl -> documents.reject(dsl, kind, row.version(), Actions.actor(authentication)), "Back to draft: " + name)));
            actions.add(new Button("Publish", click -> act(dsl -> documents.publish(dsl, kind, row.version(), Actions.actor(authentication)),
                    "Published " + name)));
        }
        return actions;
    }

    private void act(Consumer<DSLContext> action, String success) {
        Actions.run(() -> transactions.inTransaction(dsl -> {
            action.accept(dsl);
            return null;
        }), success);
        refresh();
        changed.run();
    }
}
