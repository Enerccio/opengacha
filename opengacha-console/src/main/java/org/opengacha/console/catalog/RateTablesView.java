package org.opengacha.console.catalog;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.VersionSummary;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.catalog.VersionState;
import org.opengacha.config.PityDiff;
import org.opengacha.config.VersionRef;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.console.ui.Prompt;
import org.opengacha.persistence.TransactionRunner;

/** Rate table versions: approve (by a second person), reject, publish. */
@Route("rate-tables")
@PageTitle("Rate tables")
@PermitAll
public class RateTablesView extends VerticalLayout {

    private final TransactionRunner transactions;
    private final CatalogOverview overview;
    private final RateTableVersions versions;
    private final AuthenticationContext authentication;
    private final LifecycleGrid grid = new LifecycleGrid(true);

    public RateTablesView(TransactionRunner transactions, CatalogOverview overview, RateTableVersions versions,
            AuthenticationContext authentication) {
        this.transactions = transactions;
        this.overview = overview;
        this.versions = versions;
        this.authentication = authentication;
        if (authentication.hasRole(Roles.ADMIN)) {
            grid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFrozenToEnd(true);
        }
        add(new H2("Rate tables"),
                new Paragraph("A published version is frozen. Publishing compares it with the previous published version; "
                        + "changes that are worse for players need a confirmation."),
                grid);
        refresh();
    }

    private void refresh() {
        grid.setItems(transactions.inTransaction(overview::rateTables));
    }

    private HorizontalLayout actions(VersionSummary row) {
        VersionRef ref = new VersionRef(row.id(), row.version());
        VersionState state = VersionState.valueOf(row.state());
        HorizontalLayout actions = new HorizontalLayout();
        if (state == VersionState.DRAFT) {
            actions.add(new Button("Approve", click -> {
                Actions.run(() -> transactions.inTransaction(dsl -> {
                    versions.approve(dsl, ref, Actions.actor(authentication));
                    return null;
                }), "Approved " + ref);
                refresh();
            }));
        }
        if (state == VersionState.APPROVED) {
            actions.add(new Button("Reject", click -> {
                Actions.run(() -> transactions.inTransaction(dsl -> {
                    versions.reject(dsl, ref, Actions.actor(authentication));
                    return null;
                }), "Back to draft: " + ref);
                refresh();
            }));
            actions.add(new Button("Publish", click -> Prompt.ask("Publish " + ref,
                    "Publishing freezes the version. If it is worse for players than the previous version, say why it is accepted.",
                    "Confirmation (only if needed)", false, confirmation -> {
                        PityDiff diff = Actions.call(() -> transactions.inTransaction(dsl ->
                                versions.publish(dsl, ref, Actions.actor(authentication), confirmation.isEmpty() ? null : confirmation)),
                                "Published " + ref);
                        if (diff != null && !diff.changes().isEmpty()) {
                            Actions.error("Changes against the previous version:\n" + String.join("\n",
                                    diff.changes().stream().map(Object::toString).toList()));
                        }
                        refresh();
                    })));
        }
        return actions;
    }
}
