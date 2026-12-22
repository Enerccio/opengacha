package org.opengacha.console.ui;

import com.vaadin.flow.component.applayout.AppLayout;
import com.vaadin.flow.component.applayout.DrawerToggle;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.sidenav.SideNav;
import com.vaadin.flow.component.sidenav.SideNavItem;
import com.vaadin.flow.router.Layout;
import com.vaadin.flow.server.auth.AnonymousAllowed;
import com.vaadin.flow.spring.security.AuthenticationContext;
import org.opengacha.console.ConsoleProperties;
import org.opengacha.console.Roles;
import org.opengacha.console.catalog.BannersView;
import org.opengacha.console.catalog.DropsView;
import org.opengacha.console.catalog.ImportView;
import org.opengacha.console.catalog.PoliciesView;
import org.opengacha.console.catalog.PricesView;
import org.opengacha.console.catalog.RateTablesView;
import org.opengacha.console.catalog.ShopsView;
import org.opengacha.console.operations.ApprovalsView;
import org.opengacha.console.operations.EventsView;
import org.opengacha.console.operations.StaffView;
import org.opengacha.console.players.PlayersView;
import org.opengacha.console.rewards.MailCampaignsView;
import org.opengacha.console.rewards.PromoCodesView;
import org.opengacha.console.store.StoreView;
import org.opengacha.server.staff.StaffLogins;

/** The frame of every console view: the navigation drawer and the signed-in user. */
@Layout
@AnonymousAllowed
public class MainLayout extends AppLayout {

    public MainLayout(AuthenticationContext authentication, ConsoleProperties properties, StaffLogins logins) {
        Span title = new Span("OpenGacha console");
        title.getStyle().set("font-weight", "700");
        Span user = new Span(authentication.getPrincipalName().orElse(""));
        Button logout = new Button("Sign out", VaadinIcon.SIGN_OUT.create(), click -> authentication.logout());
        logout.addThemeVariants(ButtonVariant.TERTIARY);
        HorizontalLayout header = new HorizontalLayout(new DrawerToggle(), title, user, logout);
        header.setWidthFull();
        header.setAlignItems(FlexComponent.Alignment.CENTER);
        header.expand(title);
        header.getStyle().set("padding", "0 1rem");
        addToNavbar(header);

        SideNav catalog = new SideNav("Catalog");
        if (Roles.catalog(authentication)) {
            catalog.addItem(new SideNavItem("Import", ImportView.class, VaadinIcon.UPLOAD.create()));
        }
        catalog.addItem(new SideNavItem("Rate tables", RateTablesView.class, VaadinIcon.TABLE.create()));
        catalog.addItem(new SideNavItem("Banners", BannersView.class, VaadinIcon.FLAG.create()));
        catalog.addItem(new SideNavItem("Shops", ShopsView.class, VaadinIcon.SHOP.create()));
        catalog.addItem(new SideNavItem("Prices", PricesView.class, VaadinIcon.MONEY.create()));
        catalog.addItem(new SideNavItem("Jurisdictions", PoliciesView.class, VaadinIcon.GLOBE.create()));
        catalog.addItem(new SideNavItem("Drops", DropsView.class, VaadinIcon.PACKAGE.create()));
        SideNav operations = new SideNav("Live operations");
        operations.addItem(new SideNavItem("Players", PlayersView.class, VaadinIcon.USERS.create()));
        operations.addItem(new SideNavItem("Mail campaigns", MailCampaignsView.class, VaadinIcon.ENVELOPE.create()));
        operations.addItem(new SideNavItem("Promo codes", PromoCodesView.class, VaadinIcon.TICKET.create()));
        operations.addItem(new SideNavItem("Approvals", ApprovalsView.class, VaadinIcon.CHECK_CIRCLE.create()));
        operations.addItem(new SideNavItem("Events", EventsView.class, VaadinIcon.LIST.create()));
        if (logins.users().isPresent() && Roles.admin(authentication)) {
            operations.addItem(new SideNavItem("Staff", StaffView.class, VaadinIcon.KEY.create()));
        }
        addToDrawer(catalog, operations);
        if (properties.demoStoreEnabled() && Roles.admin(authentication)) {
            SideNav demo = new SideNav("Demo");
            demo.addItem(new SideNavItem("Store", StoreView.class, VaadinIcon.GIFT.create()));
            addToDrawer(demo);
        }
    }
}
