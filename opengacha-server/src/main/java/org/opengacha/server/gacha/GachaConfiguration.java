package org.opengacha.server.gacha;

import java.time.Clock;
import java.util.List;
import java.util.TreeMap;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.common.random.RandomSource;
import org.opengacha.engine.event.Funding;
import org.opengacha.gacha.Gacha;
import org.opengacha.inventory.Inventory;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.server.config.OpenGachaProperties;
import org.opengacha.wallet.Wallet;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the catalog's banner view and the pull transaction. */
@Configuration(proxyBeanMethods = false)
class GachaConfiguration {

    @Bean
    CatalogImport catalogImport(Clock clock, OpenGachaProperties properties) {
        return new CatalogImport(clock, properties.disclosureOptions().maxStates());
    }

    @Bean
    RateTableVersions rateTableVersions(Clock clock) {
        return new RateTableVersions(clock);
    }

    @Bean
    Banners banners(Clock clock, RateTableVersions versions, OpenGachaProperties properties) {
        List<Funding> funding = new TreeMap<>(properties.disclosureFunding()).entrySet().stream()
                .map(entry -> Funding.of(entry.getKey(), entry.getValue()))
                .toList();
        return new Banners(clock, versions, funding, properties.disclosureOptions());
    }

    /** Rolls and IDs both come from the server's SecureRandom-backed source. */
    @Bean
    Gacha gacha(Clock clock, RandomSource random, Banners banners, Wallet wallet, Inventory inventory,
            PlayerPolicies policies) {
        return new Gacha(clock, random, random, banners, wallet, inventory, policies);
    }
}
