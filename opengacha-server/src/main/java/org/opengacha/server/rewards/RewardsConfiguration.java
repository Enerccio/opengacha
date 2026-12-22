package org.opengacha.server.rewards;

import java.time.Clock;
import java.time.Duration;
import org.opengacha.account.Accounts;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.common.random.RandomSource;
import org.opengacha.config.CampaignDef;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.promo.AttemptLimiter;
import org.opengacha.promo.PromoCodes;
import org.opengacha.rewards.Campaigns;
import org.opengacha.rewards.Drops;
import org.opengacha.rewards.Grants;
import org.opengacha.rewards.MailNotices;
import org.opengacha.rewards.Mailbox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.SchedulingConfigurer;

/** Wires mail, promo codes and drops, and schedules the work nobody asks for. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RewardsProperties.class)
class RewardsConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(RewardsConfiguration.class);
    private static final int BATCH = 200;
    private static final Duration DEFAULT_LEAD = Duration.ofDays(3);

    @Bean
    Campaigns campaigns(Clock clock, Grants grants) {
        return new Campaigns(clock, grants);
    }

    @Bean
    Mailbox mailbox(Clock clock, RandomSource random, Accounts accounts, Campaigns campaigns, Grants grants) {
        return new Mailbox(clock, random, accounts, campaigns, grants);
    }

    @Bean
    MailNotices mailNotices(TransactionRunner runner, Clock clock, Mailbox mailbox) {
        return new MailNotices(runner, clock, mailbox);
    }

    @Bean
    Drops drops(TransactionRunner runner, Clock clock, RandomSource random, CatalogDocuments documents, Grants grants, Mailbox mailbox) {
        return new Drops(runner, clock, random, documents, grants, mailbox);
    }

    @Bean
    PromoCodes promoCodes(Clock clock, RandomSource random, Accounts accounts, Campaigns campaigns, Grants grants, RewardsProperties properties) {
        return new PromoCodes(clock, random, accounts, campaigns, grants, properties.promo().key());
    }

    @Bean
    AttemptLimiter promoAttempts(StringRedisTemplate redis, RewardsProperties properties) {
        var promo = properties.promo();
        return new ValkeyAttemptLimiter(redis, promo.wrongPerPlayer(), promo.wrongPerAddress(), promo.window());
    }

    @Bean
    SchedulingConfigurer rewardsSchedule(Drops drops, MailNotices notices, RewardsProperties properties) {
        Duration interval = properties.interval();
        var texts = properties.notices();
        var expiring = texts == null ? null : texts.currencyExpiring();
        var grace = texts == null ? null : texts.graceEnding();
        CampaignDef.Mail expiringText = expiring == null ? null : expiring.mail("currency-expiring");
        CampaignDef.Mail graceText = grace == null ? null : grace.mail("grace-ending");
        Duration lead = expiring == null || expiring.lead() == null ? DEFAULT_LEAD : expiring.lead();
        return registrar -> {
            if (interval.isZero() || interval.isNegative()) {
                LOG.info("Drops and notices are not processed on this server (opengacha.rewards.job-interval is {})", interval);
                return;
            }
            registrar.addFixedDelayTask(() -> run("Closing abandoned drops", () -> drops.sweep(BATCH, (drop, failure) ->
                    LOG.error("Abandoned drop {} could not be delivered; trying again in an hour", drop, failure))), interval);
            if (expiringText != null) {
                registrar.addFixedDelayTask(() -> run("Sending expiry notices", () -> notices.currencyExpiring(lead, expiringText, BATCH)), interval);
            }
            if (graceText != null) {
                registrar.addFixedDelayTask(() -> run("Sending grace period notices", () -> notices.graceEnding(graceText, BATCH)), interval);
            }
        };
    }

    private static void run(String what, java.util.function.IntSupplier batch) {
        try {
            int done;
            int total = 0;
            do {
                done = batch.getAsInt();
                total += done;
            } while (done == BATCH);
            if (total > 0) {
                LOG.info("{}: {} done", what, total);
            }
        } catch (RuntimeException e) {
            LOG.error("{} failed; it will be retried", what, e);
        }
    }
}
