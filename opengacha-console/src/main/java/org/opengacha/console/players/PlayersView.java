package org.opengacha.console.players;

import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.router.RouteParameters;
import jakarta.annotation.security.PermitAll;
import java.util.List;
import org.opengacha.admin.PlayerDirectory;
import org.opengacha.admin.PlayerSummary;
import org.opengacha.console.ui.Format;
import org.opengacha.persistence.TransactionRunner;

/** Finding a player: the newest ones, or by ID or display name. */
@Route("players")
@PageTitle("Players")
@PermitAll
public class PlayersView extends VerticalLayout {

    static final int LIMIT = 200;

    public PlayersView(TransactionRunner transactions, PlayerDirectory directory) {
        Grid<PlayerSummary> grid = new Grid<>(PlayerSummary.class, false);
        grid.addColumn(p -> p.id().value()).setHeader("Player ID").setAutoWidth(true);
        grid.addColumn(PlayerSummary::region).setHeader("Region").setAutoWidth(true);
        grid.addColumn(p -> Format.orEmpty(p.displayName())).setHeader("Name").setAutoWidth(true);
        grid.addColumn(PlayerSummary::accountClass).setHeader("Class").setAutoWidth(true);
        grid.addColumn(p -> Format.at(p.createdAt())).setHeader("Created").setAutoWidth(true);
        grid.addThemeVariants(GridVariant.ROW_STRIPES);
        grid.addItemClickListener(click -> getUI().ifPresent(ui -> ui.navigate(PlayerView.class,
                new RouteParameters("id", String.valueOf(click.getItem().id().value())))));

        TextField search = new TextField();
        search.setPlaceholder("Player ID or name");
        search.setClearButtonVisible(true);
        search.setValueChangeMode(ValueChangeMode.LAZY);
        search.addValueChangeListener(change -> {
            List<PlayerSummary> found = transactions.inTransaction(dsl -> change.getValue().isBlank()
                    ? directory.newest(dsl, LIMIT)
                    : directory.search(dsl, change.getValue(), LIMIT));
            grid.setItems(found);
        });
        List<PlayerSummary> newest = transactions.inTransaction(dsl -> directory.newest(dsl, LIMIT));
        grid.setItems(newest);
        setSizeFull();
        add(new H2("Players"), search, grid);
        setFlexGrow(1, grid);
    }
}
