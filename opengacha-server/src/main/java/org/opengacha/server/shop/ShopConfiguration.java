package org.opengacha.server.shop;

import java.time.Clock;
import org.opengacha.catalog.Banners;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.common.random.RandomSource;
import org.opengacha.inventory.Inventory;
import org.opengacha.pricing.PlayerPolicies;
import org.opengacha.shop.Shops;
import org.opengacha.wallet.Wallet;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires shop versions and purchases. */
@Configuration(proxyBeanMethods = false)
class ShopConfiguration {

    @Bean
    ShopVersions shopVersions(Clock clock) {
        return new ShopVersions(clock);
    }

    @Bean
    Shops shops(Clock clock, RandomSource random, ShopVersions versions, Banners banners, Wallet wallet, Inventory inventory,
            PlayerPolicies policies) {
        return new Shops(clock, random, versions, banners, wallet, inventory, policies);
    }
}
