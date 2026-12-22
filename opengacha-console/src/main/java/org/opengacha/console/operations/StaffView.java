package org.opengacha.console.operations;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.CheckboxGroup;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.RolesAllowed;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.opengacha.admin.StaffChange;
import org.opengacha.admin.StaffUser;
import org.opengacha.admin.StaffUsers;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.console.ui.Format;
import org.opengacha.console.ui.HomeView;
import org.opengacha.console.ui.Prompt;
import org.opengacha.console.ui.StateBadge;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.admin.AdminRole;
import org.opengacha.server.staff.StaffLogins;

/** The users who sign in with a password from the database, and the changes to them that wait for a second admin. */
@Route("staff")
@PageTitle("Staff")
@RolesAllowed(Roles.ADMIN)
public class StaffView extends VerticalLayout implements BeforeEnterObserver {

    private final TransactionRunner transactions;
    private final @Nullable StaffUsers staff;
    private final AuthenticationContext authentication;
    private final Grid<StaffUser> users = new Grid<>(StaffUser.class, false);
    private final Grid<StaffChange> changes = new Grid<>(StaffChange.class, false);

    public StaffView(TransactionRunner transactions, StaffLogins logins, AuthenticationContext authentication) {
        this.transactions = transactions;
        this.staff = logins.users().orElse(null);
        this.authentication = authentication;
        users.addColumn(StaffUser::name).setHeader("Name").setAutoWidth(true);
        users.addColumn(user -> roles(user.roles())).setHeader("Roles").setAutoWidth(true);
        users.addComponentColumn(user -> new StateBadge(user.disabled() ? "DISABLED" : user.passwordSet() ? "ACTIVE" : "NO PASSWORD YET"))
                .setHeader("State").setAutoWidth(true);
        users.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFrozenToEnd(true);
        users.setAllRowsVisible(true);
        changes.addColumn(StaffChange::name).setHeader("Name").setAutoWidth(true);
        changes.addColumn(change -> switch (change.action()) {
            case CREATE -> "New user: " + roles(change.roles());
            case ROLES -> "Roles: " + roles(change.roles());
            case RESET_PASSWORD -> "New password";
            case ENABLE -> "Enable again";
        }).setHeader("Change").setAutoWidth(true);
        changes.addColumn(StaffChange::reason).setHeader("Reason").setAutoWidth(true);
        changes.addColumn(change -> change.proposedBy() + ", " + Format.at(change.proposedAt())).setHeader("Proposed").setAutoWidth(true);
        changes.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFrozenToEnd(true);
        changes.setAllRowsVisible(true);
        Button create = new Button("New user…", click -> propose(StaffChange.Action.CREATE, null));
        create.addThemeVariants(ButtonVariant.PRIMARY);
        add(new H2("Staff"), new Paragraph("Users with a password in OpenGacha's database. A second admin approves every change that gives somebody access; "
                + "disabling somebody works at once."), create, users, new H3("Waiting for a second admin"), changes);
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        if (staff == null) { // this login is off
            event.forwardTo(HomeView.class);
            return;
        }
        refresh();
    }

    private void refresh() {
        List<StaffUser> all = transactions.inTransaction(dsl -> staff.all(dsl));
        users.setItems(all);
        users.recalculateColumnWidths();
        List<StaffChange> open = transactions.inTransaction(dsl -> staff.open(dsl));
        changes.setItems(open);
        changes.recalculateColumnWidths();
    }

    private HorizontalLayout actions(StaffUser user) {
        HorizontalLayout actions = new HorizontalLayout(new Button("Roles…", click -> propose(StaffChange.Action.ROLES, user)),
                new Button("New password…", click -> propose(StaffChange.Action.RESET_PASSWORD, user)));
        actions.add(user.disabled() ? new Button("Enable…", click -> propose(StaffChange.Action.ENABLE, user))
                : new Button("Disable…", click -> Prompt.ask("Disable " + user.name(), "They are signed out at once.", "Reason", true, reason -> {
                    Actions.run(() -> transactions.inTransaction(dsl -> staff.disable(dsl, user.name(), reason, Actions.actor(authentication))), "Disabled");
                    refresh();
                })));
        return actions;
    }

    private void propose(StaffChange.Action action, @Nullable StaffUser user) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(switch (action) {
            case CREATE -> "New user";
            case ROLES -> "Roles of " + user.name();
            case RESET_PASSWORD -> "New password for " + user.name();
            case ENABLE -> "Enable " + user.name() + " again";
        });
        TextField name = new TextField("Name");
        name.setHelperText("Somebody who also signs in another way needs the same name here");
        CheckboxGroup<AdminRole> roles = new CheckboxGroup<>("Roles", AdminRole.values());
        TextField reason = new TextField("Reason");
        VerticalLayout fields = new VerticalLayout(new Paragraph(action == StaffChange.Action.CREATE || action == StaffChange.Action.RESET_PASSWORD
                ? "The admin who approves it gets a code, with which the user chooses a password." : "Another admin decides it on this page."));
        if (user == null) {
            fields.add(name);
        } else {
            name.setValue(user.name());
            roles.setValue(user.roles().stream().map(AdminRole::valueOf).collect(Collectors.toSet()));
        }
        if (action == StaffChange.Action.CREATE || action == StaffChange.Action.ROLES) {
            fields.add(roles);
        }
        fields.add(reason);
        fields.setPadding(false);
        fields.setAlignItems(FlexComponent.Alignment.STRETCH);
        dialog.add(fields);
        dialog.setWidth("28rem");
        dialog.getFooter().add(new Button("Cancel", click -> dialog.close()), new Button("Propose", click -> {
            Set<String> chosen = roles.getValue().stream().map(Enum::name).collect(Collectors.toSet());
            if (Actions.run(() -> transactions.inTransaction(dsl -> staff.propose(dsl, action, name.getValue(), chosen, reason.getValue(),
                    Actions.actor(authentication))), "Proposed")) {
                dialog.close();
                refresh();
            }
        }));
        dialog.open();
    }

    private HorizontalLayout actions(StaffChange change) {
        String me = Actions.actor(authentication).id();
        boolean own = change.proposedBy().equals(me);
        Button approve = new Button("Approve", click -> {
            StaffChange.Approved approved = Actions.call(() -> transactions.inTransaction(dsl -> staff.approve(dsl, change.id(),
                    Actions.actor(authentication))), "Approved");
            refresh();
            if (approved != null && approved.setupCode() != null) {
                code(change.name(), approved.setupCode());
            }
        });
        approve.setEnabled(!own && !change.name().equals(me));
        approve.setTooltipText(own ? "A second person must approve it" : change.name().equals(me) ? "Somebody else must decide what is about you" : null);
        return new HorizontalLayout(approve, new Button(own ? "Take back" : "Reject", click -> Prompt.ask("Turn the change down", "Nothing changes.",
                "Reason", false, reason -> {
                    Actions.run(() -> transactions.inTransaction(dsl -> staff.reject(dsl, change.id(), Actions.actor(authentication), reason)), "Rejected");
                    refresh();
                })));
    }

    private static void code(String name, String code) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Setup code for " + name);
        TextField text = new TextField("Code");
        text.setValue(code);
        text.setReadOnly(true);
        text.setWidthFull();
        dialog.add(new Paragraph("Give it to " + name + " in private. They choose a password with it under \"Set or change a password\" on the "
                + "sign-in page. It is shown only now, and works once."), text);
        dialog.setWidth("30rem");
        dialog.setCloseOnOutsideClick(false);
        dialog.getFooter().add(new Button("Done", click -> dialog.close()));
        dialog.open();
    }

    private static String roles(Set<String> roles) {
        return String.join(", ", List.copyOf(new TreeSet<>(roles)));
    }
}
