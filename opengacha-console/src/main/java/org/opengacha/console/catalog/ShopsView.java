package org.opengacha.console.catalog;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.VersionSummary;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.catalog.VersionState;
import org.opengacha.config.ShopDef;
import org.opengacha.config.VersionRef;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.persistence.TransactionRunner;

/** Shop versions: approve (by a second person), reject, publish; click one for its offers. */
@Route("shops")
@PageTitle("Shops")
@PermitAll
public class ShopsView extends VerticalLayout {

    private final TransactionRunner transactions;
    private final CatalogOverview overview;
    private final ShopVersions versions;
    private final AuthenticationContext authentication;
    private final LifecycleGrid grid = new LifecycleGrid(true);

    public ShopsView(TransactionRunner transactions, CatalogOverview overview, ShopVersions versions,
            AuthenticationContext authentication) {
        this.transactions = transactions;
        this.overview = overview;
        this.versions = versions;
        this.authentication = authentication;
        if (authentication.hasRole(Roles.ADMIN)) {
            grid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFrozenToEnd(true);
        }
        grid.setItemDetailsRenderer(new ComponentRenderer<>(this::offers));
        add(new H2("Shops"), new Paragraph("The highest published version of a shop is the one players see."), grid);
        refresh();
    }

    private void refresh() {
        grid.setItems(transactions.inTransaction(overview::shops));
    }

    private Component offers(VersionSummary row) {
        ShopDef shop = transactions.inTransaction(dsl -> versions.version(dsl, new VersionRef(row.id(), row.version())));
        UnorderedList list = new UnorderedList();
        for (ShopDef.Offer offer : shop.offers()) {
            String goods = switch (offer.goods()) {
                case ShopDef.Goods.Item item -> item.count() + " × " + item.item();
                case ShopDef.Goods.Featured featured -> "a featured item of " + featured.banner()
                        + (featured.rarity() == null ? "" : " (rarity " + featured.rarity() + ")");
                case ShopDef.Goods.Currency currency -> currency.amount() + " " + currency.currency();
            };
            String limit = offer.limit() == null ? "no limit"
                    : "limit " + offer.limit().perPlayer() + " (" + offer.limit().reset().name().toLowerCase(java.util.Locale.ROOT) + ")";
            list.add(new ListItem(offer.id() + ": " + goods + " for " + offer.price().amount() + " " + offer.price().currency()
                    + ", " + limit));
        }
        return list;
    }

    private HorizontalLayout actions(VersionSummary row) {
        VersionRef ref = new VersionRef(row.id(), row.version());
        VersionState state = VersionState.valueOf(row.state());
        HorizontalLayout actions = new HorizontalLayout();
        if (state == VersionState.DRAFT) {
            actions.add(new Button("Approve", click -> act(dsl -> versions.approve(dsl, ref, Actions.actor(authentication)), "Approved " + ref)));
        }
        if (state == VersionState.APPROVED) {
            actions.add(new Button("Reject", click -> act(dsl -> versions.reject(dsl, ref, Actions.actor(authentication)), "Back to draft: " + ref)));
            actions.add(new Button("Publish", click -> act(dsl -> versions.publish(dsl, ref, Actions.actor(authentication)), "Published " + ref)));
        }
        return actions;
    }

    private void act(java.util.function.Consumer<org.jooq.DSLContext> action, String success) {
        Actions.run(() -> transactions.inTransaction(dsl -> {
            action.accept(dsl);
            return null;
        }), success);
        refresh();
    }
}
