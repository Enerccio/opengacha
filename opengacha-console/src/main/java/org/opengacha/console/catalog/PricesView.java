package org.opengacha.console.catalog;

import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import java.util.List;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.VersionSummary;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.config.JurisdictionPoliciesDef.EstimateMethod;
import org.opengacha.config.PriceCatalogDef;
import org.opengacha.config.VersionedDocument.Kind;
import org.opengacha.console.ui.Format;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.pricing.PriceReport;

/** Price catalog versions, and what every price in the game is worth in money with any of them. */
@Route("prices")
@PageTitle("Prices")
@PermitAll
public class PricesView extends VerticalLayout {

    private final TransactionRunner transactions;
    private final CatalogOverview overview;
    private final CatalogDocuments documents;
    private final PriceReport report;
    private final ComboBox<Integer> version = new ComboBox<>("Price catalog");
    private final ComboBox<EstimateMethod> method = new ComboBox<>("Method", EstimateMethod.values());
    private final Grid<PriceReport.Line> lines = new Grid<>(PriceReport.Line.class, false);

    public PricesView(TransactionRunner transactions, CatalogOverview overview, CatalogDocuments documents, PriceReport report,
            AuthenticationContext authentication) {
        this.transactions = transactions;
        this.overview = overview;
        this.documents = documents;
        this.report = report;

        lines.addColumn(PriceReport.Line::what).setHeader("Price of").setAutoWidth(true).setSortable(true);
        lines.addColumn(line -> line.amount() + " " + line.currency()).setHeader("In game").setAutoWidth(true);
        lines.addColumn(line -> line.platform().name()).setHeader("Store").setAutoWidth(true).setSortable(true);
        lines.addColumn(line -> Format.money(line.estimate().money())).setHeader("In money").setAutoWidth(true);
        lines.addColumn(line -> line.leftover() == null ? "" : line.leftover() + " " + line.currency()
                + (line.flagged() ? " (over the limit)" : "")).setHeader("Least left over").setAutoWidth(true);
        lines.addThemeVariants(GridVariant.ROW_STRIPES);
        lines.setHeight("32rem");
        method.setValue(EstimateMethod.NO_DISCOUNT);
        method.setItemLabelGenerator(m -> m.name().toLowerCase(java.util.Locale.ROOT));
        version.setItemLabelGenerator(v -> "v" + v);
        version.addValueChangeListener(change -> show());
        method.addValueChangeListener(change -> show());
        add(new H2("Prices"), new Paragraph("The highest published version is in force. Changing a price or what a product grants needs a new version."),
                new DocumentGrid(transactions, overview, documents, authentication, Kind.PRICE_CATALOG, this::load),
                new H3("What prices are worth"),
                new Paragraph("Always shown here, whatever players see. \"Least left over\" is what a player who starts with nothing is left with "
                        + "after buying the best-fitting packs for this price."),
                new HorizontalLayout(version, method), lines);
        load();
    }

    private void load() {
        List<VersionSummary> versions = transactions.inTransaction(dsl -> overview.documents(dsl, Kind.PRICE_CATALOG.name()));
        version.setItems(versions.stream().map(VersionSummary::version).toList());
        versions.stream().filter(v -> v.publishedAt() != null).reduce((a, b) -> b)
                .or(() -> versions.stream().reduce((a, b) -> b))
                .ifPresent(v -> version.setValue(v.version()));
        show();
    }

    private void show() {
        lines.setItems(version.getValue() == null || method.getValue() == null ? List.of() : transactions.inTransaction(dsl ->
                report.lines(dsl, (PriceCatalogDef) documents.version(dsl, Kind.PRICE_CATALOG, version.getValue()), method.getValue())));
    }
}
