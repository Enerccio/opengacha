package org.opengacha.server.region;

import java.util.List;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.region.Region;
import org.opengacha.persistence.region.RegionStore;
import org.opengacha.server.config.OpenGachaProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * At startup, validates the configured regions and writes them to the database. The server does
 * not start with a missing or contradictory region configuration.
 */
@Component
public class RegionSynchronizer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RegionSynchronizer.class);

    private final OpenGachaProperties properties;
    private final TransactionRunner transactions;
    private final RegionStore regions;

    public RegionSynchronizer(OpenGachaProperties properties, TransactionRunner transactions, RegionStore regions) {
        this.properties = properties;
        this.transactions = transactions;
        this.regions = regions;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<Region> configured = properties.validatedRegions();
        List<Region> stored = transactions.inTransaction(dsl -> {
            regions.synchronize(dsl, configured);
            return regions.findAll(dsl);
        });
        for (Region region : stored) {
            boolean active = configured.contains(region);
            log.info(
                    "Region {} '{}': timezone {}, daily reset {}{}",
                    region.id(),
                    region.code(),
                    region.timezone(),
                    region.dailyReset(),
                    active ? "" : " (in the database but not configured)");
        }
    }
}
