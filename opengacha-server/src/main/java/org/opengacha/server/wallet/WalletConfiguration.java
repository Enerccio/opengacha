package org.opengacha.server.wallet;

import java.time.Clock;
import java.time.Duration;
import org.opengacha.common.random.RandomSource;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.config.OpenGachaProperties;
import org.opengacha.wallet.Reconciliation;
import org.opengacha.wallet.Wallet;
import org.opengacha.wallet.WalletJobs;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Wires the wallet and schedules lot expiry and the end of banners' currencies every
 * {@code opengacha.wallet.expiry-interval}. The jobs are idempotent, so every server can run them.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
class WalletConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(WalletConfiguration.class);
    private static final int PLAYERS_PER_BATCH = 500;

    @Bean
    Wallet wallet(Clock clock, RandomSource random) {
        return new Wallet(clock, random);
    }

    @Bean
    Reconciliation reconciliation(Clock clock) {
        return new Reconciliation(clock);
    }

    @Bean
    WalletJobs walletJobs(Wallet wallet, TransactionRunner runner, Clock clock) {
        return new WalletJobs(wallet, runner, clock);
    }

    @Bean
    SchedulingConfigurer walletSchedule(WalletJobs jobs, OpenGachaProperties properties) {
        return registrar -> schedule(registrar, jobs, properties.expiryInterval());
    }

    private static void schedule(ScheduledTaskRegistrar registrar, WalletJobs jobs, Duration interval) {
        if (interval.isZero() || interval.isNegative()) {
            LOG.info("Lot expiry is not scheduled on this server (opengacha.wallet.expiry-interval is {})", interval);
            return;
        }
        registrar.addFixedDelayTask(() -> {
            try {
                int players;
                do {
                    players = jobs.expireDue(PLAYERS_PER_BATCH);
                    if (players > 0) {
                        LOG.info("Expired currency lots of {} players", players);
                    }
                } while (players == PLAYERS_PER_BATCH);
            } catch (RuntimeException e) {
                LOG.error("Lot expiry failed; it will be retried", e);
            }
        }, interval);
        registrar.addFixedDelayTask(() -> {
            try {
                jobs.endBannerScopes().forEach(ended -> LOG.info("Ended currency {} in region {}: {} players", ended.currency(), ended.region(), ended.players()));
            } catch (RuntimeException e) {
                LOG.error("Ending the currencies of ended banners failed; it will be retried", e);
            }
        }, interval);
    }
}
