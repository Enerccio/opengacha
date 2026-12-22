package org.opengacha.console.ui;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.H1;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.login.LoginForm;
import com.vaadin.flow.component.login.LoginI18n;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.PasswordField;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.server.VaadinServletRequest;
import com.vaadin.flow.server.VaadinServletResponse;
import com.vaadin.flow.server.auth.AnonymousAllowed;
import java.time.Clock;
import org.opengacha.admin.StaffUsers;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.server.staff.ConsoleSessions;
import org.opengacha.server.staff.StaffAuthentication;
import org.opengacha.server.staff.StaffLogin;
import org.opengacha.server.staff.StaffLogins;
import org.opengacha.server.staff.StaffMember;

/** Every login that is switched on: a form for passwords, a button for each other site, and a field for tokens. */
@Route(value = "login", autoLayout = false)
@PageTitle("Sign in")
@AnonymousAllowed
public class LoginView extends VerticalLayout implements BeforeEnterObserver {

    private static final String WIDTH = "20rem";

    private final LoginForm login = new LoginForm();
    private final StaffLogins logins;
    private final Clock clock;

    public LoginView(StaffLogins logins, Clock clock) {
        this.logins = logins;
        this.clock = clock;
        setSizeFull();
        setAlignItems(FlexComponent.Alignment.CENTER);
        setJustifyContentMode(FlexComponent.JustifyContentMode.CENTER);
        LoginI18n texts = LoginI18n.createDefault();
        texts.getErrorMessage().setTitle("Not signed in");
        texts.getErrorMessage().setMessage("The name or password is wrong, you have no role here, there were too many attempts, or the login service is not available.");
        login.setI18n(texts);
        login.setAction("login");
        login.setForgotPasswordButtonVisible(false);
        add(new H1("OpenGacha console"), login);
        for (StaffLogin.Browser site : logins.browser()) {
            Button button = new Button(site.label(), click -> UI.getCurrent().getPage().setLocation("login/start/" + site.id()));
            button.setWidth(WIDTH);
            add(button);
        }
        if (logins.tokens()) {
            PasswordField token = new PasswordField("Token");
            token.setWidth(WIDTH);
            token.setAutocomplete(com.vaadin.flow.component.textfield.Autocomplete.OFF);
            Button use = new Button("Sign in with a token", click -> token(token.getValue()));
            use.setWidth(WIDTH);
            add(token, use);
        }
        if (logins.users().isPresent()) {
            add(new Button("Set or change a password", click -> password()));
        }
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        login.setError(event.getLocation().getQueryParameters().getParameters().containsKey("error"));
    }

    private void token(String token) {
        if (token.isBlank()) {
            return;
        }
        VaadinServletRequest request = VaadinServletRequest.getCurrent();
        StaffMember member = Actions.call(() -> logins.token(token.strip(), request.getRemoteAddr())
                .orElseThrow(() -> new DomainException(new DomainError.Unauthenticated("The token is not valid, or you have no role here"))), null);
        if (member != null) {
            ConsoleSessions.signIn(new StaffAuthentication(member, clock.instant()), request.getHttpServletRequest(),
                    VaadinServletResponse.getCurrent().getHttpServletResponse());
            UI.getCurrent().getPage().setLocation("/console/");
        }
    }

    private void password() {
        String address = VaadinServletRequest.getCurrent().getRemoteAddr();
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Set or change a password");
        TextField name = new TextField("Name");
        PasswordField current = new PasswordField("Setup code or current password");
        PasswordField chosen = new PasswordField("New password");
        chosen.setHelperText("At least " + StaffUsers.MIN_PASSWORD + " characters");
        PasswordField again = new PasswordField("New password again");
        VerticalLayout fields = new VerticalLayout(new Paragraph("For users that an admin created in the console."), name, current, chosen, again);
        fields.setPadding(false);
        fields.setAlignItems(FlexComponent.Alignment.STRETCH);
        dialog.add(fields);
        dialog.setWidth("26rem");
        dialog.getFooter().add(new Button("Cancel", click -> dialog.close()), new Button("Set password", click -> {
            if (!chosen.getValue().equals(again.getValue())) {
                Actions.error("The new passwords are different");
            } else if (Actions.run(() -> logins.setPassword(name.getValue(), current.getValue(), chosen.getValue(), address),
                    "Password set. You can sign in with it now.")) {
                dialog.close();
            }
        }));
        dialog.open();
    }
}
