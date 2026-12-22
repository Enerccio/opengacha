package org.opengacha.console.operations;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.router.RouteParameters;
import com.vaadin.flow.router.RouterLink;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import java.util.List;
import org.opengacha.admin.AdminGrants;
import org.opengacha.admin.Proposal;
import org.opengacha.console.Roles;
import org.opengacha.console.players.PlayerView;
import org.opengacha.console.ui.Actions;
import org.opengacha.console.ui.Format;
import org.opengacha.console.ui.Prompt;
import org.opengacha.console.ui.StateBadge;
import org.opengacha.persistence.TransactionRunner;

/** Grants and mail that wait for a second admin. */
@Route("approvals")
@PageTitle("Approvals")
@PermitAll
public class ApprovalsView extends VerticalLayout {

    private static final int HISTORY = 200;

    private final TransactionRunner transactions;
    private final AdminGrants grants;
    private final AuthenticationContext authentication;
    private final Grid<Proposal> grid = new Grid<>(Proposal.class, false);
    private final Checkbox decided = new Checkbox("Show decided ones");

    public ApprovalsView(TransactionRunner transactions, AdminGrants grants, AuthenticationContext authentication) {
        this.transactions = transactions;
        this.grants = grants;
        this.authentication = authentication;
        grid.addComponentColumn(p -> new RouterLink(String.valueOf(p.player().value()), PlayerView.class,
                new RouteParameters("id", String.valueOf(p.player().value())))).setHeader("Player").setAutoWidth(true);
        grid.addColumn(p -> p.mail() ? "Mail \"" + p.title() + "\"" : "Grant").setHeader("What").setAutoWidth(true);
        grid.addColumn(p -> Format.rewards(p.lines())).setHeader("Gives").setAutoWidth(true);
        grid.addColumn(p -> Format.orEmpty(p.reason()) + (p.ticketRef() == null ? "" : " (" + p.ticketRef() + ")")).setHeader("Reason").setAutoWidth(true);
        grid.addColumn(p -> p.proposedBy() + ", " + Format.at(p.proposedAt())).setHeader("Proposed").setAutoWidth(true);
        grid.addComponentColumn(p -> new StateBadge(p.state().name())).setHeader("State").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(p -> p.decidedBy() == null ? "" : p.decidedBy() + ", " + Format.at(p.decidedAt())
                + (p.decisionReason() == null ? "" : ": " + p.decisionReason())).setHeader("Decided").setAutoWidth(true);
        if (authentication.hasRole(Roles.ADMIN)) {
            grid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFrozenToEnd(true);
        }
        grid.setAllRowsVisible(true);
        decided.addValueChangeListener(change -> refresh());
        add(new H2("Approvals"), new Paragraph("Grants and mail that are more than one admin may give alone. Propose them on the player's page; "
                + "approving one carries it out at once."), decided, grid);
        refresh();
    }

    private void refresh() {
        List<Proposal> rows = transactions.inTransaction(dsl -> decided.getValue() ? grants.all(dsl, HISTORY) : grants.open(dsl));
        grid.setItems(rows);
        grid.recalculateColumnWidths();
    }

    private HorizontalLayout actions(Proposal proposal) {
        HorizontalLayout actions = new HorizontalLayout();
        if (proposal.state() == Proposal.State.PROPOSED) {
            boolean own = proposal.proposedBy().equals(Actions.actor(authentication).id());
            Button approve = new Button("Approve", click -> {
                Actions.run(() -> grants.approve(proposal.id(), Actions.actor(authentication)), "Approved and carried out");
                refresh();
            });
            approve.setEnabled(!own);
            approve.setTooltipText(own ? "A second person must approve it" : null);
            actions.add(approve, new Button(own ? "Take back" : "Reject", click -> Prompt.ask("Turn the proposal down", "Nothing is granted.",
                    "Reason", false, reason -> {
                        Actions.run(() -> transactions.inTransaction(dsl -> grants.reject(dsl, proposal.id(), Actions.actor(authentication), reason)),
                                "Rejected");
                        refresh();
                    })));
        }
        return actions;
    }
}
