package org.opengacha.console.catalog;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.data.renderer.ComponentRenderer;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.PermitAll;
import java.util.Arrays;
import java.util.Locale;
import org.opengacha.account.AgeStatus;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.VersionSummary;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.config.JurisdictionPoliciesDef;
import org.opengacha.config.VersionedDocument.Kind;
import org.opengacha.console.ui.Format;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.pricing.MoneyContext;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PlayerTerms;

/** Jurisdiction policy versions, and a preview of what a player somewhere would see and may do. */
@Route("policies")
@PageTitle("Jurisdictions")
@PermitAll
public class PoliciesView extends VerticalLayout {

    private final TransactionRunner transactions;
    private final CatalogDocuments documents;
    private final PlayerPolicies policies;
    private final ComboBox<String> country = new ComboBox<>("Country");
    private final ComboBox<AgeStatus> age = new ComboBox<>("Age", AgeStatus.values());
    private final Checkbox consent = new Checkbox("Guardian consent");
    private final Checkbox optedOut = new Checkbox("Opted out of paid pulls");
    private final Div preview = new Div();

    public PoliciesView(TransactionRunner transactions, CatalogOverview overview, CatalogDocuments documents, PlayerPolicies policies,
            AuthenticationContext authentication) {
        this.transactions = transactions;
        this.documents = documents;
        this.policies = policies;
        DocumentGrid grid = new DocumentGrid(transactions, overview, documents, authentication, Kind.JURISDICTION_POLICIES, this::preview);
        grid.setItemDetailsRenderer(new ComponentRenderer<>(this::details));

        country.setItems(Arrays.stream(Locale.getISOCountries()).sorted().toList());
        country.setItemLabelGenerator(code -> code + " · " + Locale.of("", code).getDisplayCountry(Locale.ENGLISH));
        country.setPlaceholder("Unknown");
        country.setClearButtonVisible(true);
        age.setValue(AgeStatus.UNKNOWN);
        country.addValueChangeListener(change -> preview());
        age.addValueChangeListener(change -> preview());
        consent.addValueChangeListener(change -> preview());
        optedOut.addValueChangeListener(change -> preview());
        HorizontalLayout form = new HorizontalLayout(country, age, consent, optedOut);
        form.setAlignItems(FlexComponent.Alignment.BASELINE);
        add(new H2("Jurisdictions"), new Paragraph("The highest published version is in force; click a version for its rules. "
                + "Without one, nothing is restricted."), grid, new H3("Preview"), new Paragraph("With the policies in force:"), form, preview);
        preview();
    }

    private Component details(VersionSummary row) {
        JurisdictionPoliciesDef def = (JurisdictionPoliciesDef) transactions.inTransaction(dsl ->
                documents.version(dsl, Kind.JURISDICTION_POLICIES, row.version()));
        UnorderedList list = new UnorderedList();
        for (JurisdictionPoliciesDef.Policy policy : def.policies()) {
            list.add(new ListItem(policy.id() + (policy.countries().size() < 2 ? "" : " (" + String.join(", ", policy.countries()) + ")")
                    + ": estimates " + lower(policy.moneyEstimate()) + " by " + lower(policy.estimateMethod())
                    + "; minors buying paid currency " + lower(policy.paidCurrency()) + ", paid pulls " + lower(policy.paidRandomRewards())
                    + "; unknown age is " + (policy.unknownAgeIsMinor() ? "a minor" : "an adult")
                    + "; opting out of paid pulls " + (policy.optOut() ? "offered" : "not offered")));
        }
        return list;
    }

    private void preview() {
        PlayerTerms terms = transactions.inTransaction(dsl -> policies.terms(dsl, new PlayerPolicies.Subject(country.getValue(),
                country.getValue(), age.getValue() == null ? AgeStatus.UNKNOWN : age.getValue(), consent.getValue(), optedOut.getValue()),
                MoneyContext.UNKNOWN));
        preview.removeAll();
        preview.add(Format.terms(terms));
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
