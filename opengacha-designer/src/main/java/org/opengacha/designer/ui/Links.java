package org.opengacha.designer.ui;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.router.QueryParameters;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.opengacha.config.Problem;
import org.opengacha.designer.workspace.Definition;
import org.opengacha.designer.workspace.Snapshot;

/** Where each definition is edited. */
final class Links {

    private Links() {}

    static String title(String section) {
        return switch (section) {
            case "rate_table" -> "Rate tables";
            case "banner" -> "Banners";
            case "banner_types" -> "Banner types";
            case "pity_pools" -> "Pity pools";
            case "items" -> "Items";
            case "categories" -> "Categories";
            case "pools" -> "Item pools";
            case "reward_rules" -> "Pull rewards";
            case "currencies" -> "Currencies";
            case "acquisition_rules" -> "Duplicates";
            case "shop" -> "Shops";
            case "grant_sources" -> "Grant sources";
            case "store_products" -> "Store products";
            case "price_catalog" -> "Prices";
            case "jurisdiction_policies" -> "Jurisdictions";
            case "drop_types" -> "Drops";
            case "mail_campaign" -> "Mail campaigns";
            case "promo_campaign" -> "Promo codes";
            default -> section;
        };
    }

    static void open(Definition definition) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("id", definition.id());
        if (definition.version() != null) {
            query.put("version", definition.version());
        }
        UI.getCurrent().navigate(definition.section().equals("rate_table") ? "rate-table" : "section/" + definition.section(),
                QueryParameters.simple(query));
    }

    static void openFile(String file, int line) {
        UI.getCurrent().navigate("", QueryParameters.simple(Map.of("file", file, "line", String.valueOf(line))));
    }

    static void open(Problem problem, Snapshot snapshot) {
        snapshot.definitionAt(problem.location().file(), problem.location().line())
                .ifPresentOrElse(Links::open, () -> openFile(problem.location().file(), problem.location().line()));
    }

    static Optional<Definition> definition(Snapshot snapshot, String section, QueryParameters query) {
        return query.getSingleParameter("id").flatMap(id ->
                snapshot.definition(section, id, query.getSingleParameter("version").orElse(null)));
    }
}
