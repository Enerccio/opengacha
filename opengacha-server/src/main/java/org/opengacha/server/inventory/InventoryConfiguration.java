package org.opengacha.server.inventory;

import java.time.Clock;
import org.opengacha.inventory.Inventory;
import org.opengacha.rewards.Grants;
import org.opengacha.wallet.Wallet;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the inventory and the grant path. */
@Configuration(proxyBeanMethods = false)
class InventoryConfiguration {

    @Bean
    Inventory inventory(Clock clock, Wallet wallet) {
        return new Inventory(clock, wallet);
    }

    @Bean
    Grants grants(Clock clock, Wallet wallet, Inventory inventory) {
        return new Grants(clock, wallet, inventory);
    }
}
