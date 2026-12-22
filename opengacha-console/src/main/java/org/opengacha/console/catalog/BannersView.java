package org.opengacha.console.catalog;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.datetimepicker.DateTimePicker;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.RateChanges;
import org.opengacha.admin.VersionSummary;
import org.opengacha.catalog.BannerView;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.VersionState;
import org.opengacha.common.id.BannerId;
import org.opengacha.config.VersionRef;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.console.ui.Format;
import org.opengacha.console.ui.Prompt;
import org.opengacha.console.ui.StateBadge;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.region.Region;
import org.opengacha.persistence.region.RegionStore;

/** Banners: approve and publish, then each region's schedule state and the kill switch. */
@Route("banners")
@PageTitle("Banners")
@PermitAll
public class BannersView extends VerticalLayout {

    private record RegionRow(Region region, BannerView view) {}

    private final TransactionRunner transactions;
    private final CatalogOverview overview;
    private final Banners banners;
    private final RegionStore regions;
    private final Clock clock;
    private final RateChanges rateChanges;
    private final AuthenticationContext authentication;
    private final LifecycleGrid grid = new LifecycleGrid(false);

    public BannersView(TransactionRunner transactions, CatalogOverview overview, Banners banners, RegionStore regions, Clock clock,
            RateChanges rateChanges, AuthenticationContext authentication) {
        this.transactions = transactions;
        this.overview = overview;
        this.banners = banners;
        this.regions = regions;
        this.clock = clock;
        this.rateChanges = rateChanges;
        this.authentication = authentication;
        if (authentication.hasRole(Roles.ADMIN)) {
            grid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFrozenToEnd(true);
        }
        grid.setItemDetailsRenderer(new ComponentRenderer<>(this::regionDetails));
        add(new H2("Banners"),
                new Paragraph("Publishing needs the rate table to be published first. Click a published banner to see it per "
                        + "region and to pause or resume it there."),
                grid);
        refresh();
    }

    private void refresh() {
        grid.setItems(transactions.inTransaction(overview::banners));
    }

    private HorizontalLayout actions(VersionSummary row) {
        BannerId id = new BannerId(row.id());
        VersionState state = VersionState.valueOf(row.state());
        HorizontalLayout actions = new HorizontalLayout();
        if (state == VersionState.DRAFT) {
            actions.add(new Button("Approve", click -> {
                Actions.run(() -> transactions.inTransaction(dsl -> {
                    banners.approve(dsl, id, Actions.actor(authentication));
                    return null;
                }), "Approved " + id);
                refresh();
            }));
        }
        if (state == VersionState.APPROVED) {
            actions.add(new Button("Publish", click -> {
                Actions.run(() -> transactions.inTransaction(dsl -> {
                    banners.publish(dsl, id, Actions.actor(authentication));
                    return null;
                }), "Published " + id);
                refresh();
            }));
        }
        return actions;
    }

    private Component regionDetails(VersionSummary row) {
        if (!row.state().equals(VersionState.PUBLISHED.name())) {
            return new Span("Not published yet.");
        }
        BannerId id = new BannerId(row.id());
        List<RegionRow> rows = transactions.inTransaction(dsl -> {
            List<RegionRow> found = new ArrayList<>();
            for (Region region : regions.findAll(dsl)) {
                banners.view(dsl, id, region.id(), clock.instant()).ifPresent(view -> found.add(new RegionRow(region, view)));
            }
            return found;
        });
        Grid<RegionRow> grid = new Grid<>(RegionRow.class, false);
        grid.addColumn(r -> r.region().code()).setHeader("Region").setAutoWidth(true);
        grid.addComponentColumn(r -> new StateBadge(r.view().paused() ? "PAUSED" : r.view().status().name())).setHeader("State");
        grid.addColumn(r -> Format.at(r.view().startsAt())).setHeader("Starts").setAutoWidth(true);
        grid.addColumn(r -> Format.at(r.view().endsAt())).setHeader("Ends").setAutoWidth(true);
        grid.addColumn(r -> r.view().rates().ref().toString()).setHeader("Rates").setAutoWidth(true);
        if (authentication.hasRole(Roles.ADMIN)) {
            grid.addComponentColumn(r -> r.view().paused()
                    ? new Button("Resume", click -> reason("Resume " + id + " in " + r.region().code(), (dsl, reason) ->
                            banners.resume(dsl, id, r.region().id(), Actions.actor(authentication), reason)))
                    : new Button("Pause", click -> reason("Pause " + id + " in " + r.region().code(), (dsl, reason) ->
                            banners.pause(dsl, id, r.region().id(), Actions.actor(authentication), reason)))).setHeader("Kill switch");
            grid.addComponentColumn(r -> new Button("Change rates…", click -> changeRates(id, r))).setHeader("Change").setAutoWidth(true);
        }
        grid.setItems(rows);
        grid.setAllRowsVisible(true);
        return grid;
    }

    /** Asks a second admin for another version of the rate table; it can start later. */
    private void changeRates(BannerId id, RegionRow row) {
        ComboBox<VersionRef> table = new ComboBox<>("Rate table");
        table.setItems(transactions.inTransaction(overview::rateTables).stream().filter(v -> v.state().equals(VersionState.PUBLISHED.name()))
                .map(v -> new VersionRef(v.id(), v.version())).filter(ref -> !ref.equals(row.view().rates().ref())).toList());
        table.setWidthFull();
        DateTimePicker from = new DateTimePicker("Starts at (UTC)");
        from.setHelperText("Empty: as soon as it is approved");
        TextField reason = new TextField("Reason");
        reason.setWidthFull();
        Dialog dialog = new Dialog(new Paragraph("In use now: " + row.view().rates().ref() + ". A second admin decides under Approvals."),
                table, from, reason);
        dialog.setHeaderTitle("Change the rates of " + id + " in " + row.region().code());
        dialog.getFooter().add(new Button("Cancel", click -> dialog.close()), new Button("Propose", click -> {
            if (table.getValue() == null || reason.isEmpty()) {
                Actions.error("Choose a rate table and give a reason");
                return;
            }
            if (Actions.run(() -> transactions.inTransaction(dsl -> rateChanges.propose(dsl, id, row.region().id(), table.getValue(),
                    from.getValue() == null ? null : from.getValue().toInstant(ZoneOffset.UTC), reason.getValue(), Actions.actor(authentication))),
                    "Proposed. A second admin finds it under Approvals")) {
                dialog.close();
            }
        }));
        dialog.open();
    }

    private void reason(String title, java.util.function.BiConsumer<org.jooq.DSLContext, String> action) {
        Prompt.ask(title, "The kill switch takes effect at once for every player in the region.", "Reason", true, reason -> {
            Actions.run(() -> transactions.inTransaction(dsl -> {
                action.accept(dsl, reason);
                return null;
            }), title + ": done");
            refresh();
        });
    }
}
