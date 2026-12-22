package org.opengacha.console.catalog;

import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Locale;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.config.DropTypesDef;
import org.opengacha.config.VersionedDocument.Kind;
import org.opengacha.persistence.TransactionRunner;

/** Drop type versions: what chests and world drops contain, with the chances. */
@Route("drops")
@PageTitle("Drops")
@PermitAll
public class DropsView extends VerticalLayout {

    public DropsView(TransactionRunner transactions, CatalogOverview overview, CatalogDocuments documents, AuthenticationContext authentication) {
        DocumentGrid grid = new DocumentGrid(transactions, overview, documents, authentication, Kind.DROP_TYPES, () -> {});
        grid.setItemDetailsRenderer(new ComponentRenderer<>(row -> details((DropTypesDef) transactions.inTransaction(dsl ->
                documents.version(dsl, Kind.DROP_TYPES, row.version())))));
        add(new H2("Drops"), new Paragraph("Chests and world drops. The highest published version is in force; click a version for its types."), grid);
    }

    private static UnorderedList details(DropTypesDef def) {
        UnorderedList list = new UnorderedList();
        for (DropTypesDef.DropType type : def.types()) {
            ListItem item = new ListItem(type.id() + ": when left behind, " + type.onAbandon().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                    + (type.abandonAfter() == null ? "" : " after " + type.abandonAfter().toString().substring(2).toLowerCase(Locale.ROOT))
                    + (type.playerClaim() ? "; the client picks it up" : "; a game service picks it up")
                    + (type.loot().isEmpty() ? "; the game service says what is inside" : ""));
            UnorderedList loot = new UnorderedList();
            for (DropTypesDef.Loot choice : type.loot()) {
                BigDecimal percent = BigDecimal.valueOf(100L * choice.weight()).divide(BigDecimal.valueOf(type.totalWeight()), 2, RoundingMode.HALF_UP);
                loot.add(new ListItem(percent.stripTrailingZeros().toPlainString() + " %: "
                        + String.join(", ", choice.rewards().stream().map(Object::toString).toList())));
            }
            if (!type.loot().isEmpty()) {
                item.add(loot);
            }
            list.add(item);
        }
        return list;
    }
}
