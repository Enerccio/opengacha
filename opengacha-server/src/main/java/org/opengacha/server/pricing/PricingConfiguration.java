package org.opengacha.server.pricing;

import java.time.Clock;
import org.opengacha.account.Accounts;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.pricing.PriceReport;
import org.opengacha.pricing.PurchaseValues;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires price catalogs, jurisdiction policies and what is computed from them. */
@Configuration(proxyBeanMethods = false)
class PricingConfiguration {

    @Bean
    CatalogDocuments catalogDocuments(Clock clock) {
        return new CatalogDocuments(clock);
    }

    @Bean
    PlayerPolicies playerPolicies(Clock clock, Accounts accounts, CatalogDocuments documents, ShopVersions shops) {
        return new PlayerPolicies(clock, accounts, documents, shops);
    }

    @Bean
    PriceReport priceReport(Clock clock, ShopVersions shops) {
        return new PriceReport(clock, shops);
    }

    @Bean
    PurchaseValues purchaseValues(Accounts accounts, CatalogDocuments documents) {
        return new PurchaseValues(accounts, documents);
    }
}
