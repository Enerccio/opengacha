package org.opengacha.server.monitoring;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.opengacha.admin.Backlog;
import org.opengacha.admin.RateMonitor;
import org.opengacha.audit.EventLog;
import org.opengacha.catalog.RateTableVersions;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.wallet.Reconciliation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.IntervalTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/** Schedules the checks of {@link Monitoring}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MonitoringProperties.class)
class MonitoringConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(MonitoringConfiguration.class);
    /** So that a restart does not read the whole ledger while the server warms up. */
    private static final Duration MAX_INITIAL_DELAY = Duration.ofMinutes(5);

    @Bean
    Monitoring monitoring(TransactionRunner runner, Clock clock, EventLog events, RateTableVersions versions, Reconciliation reconciliation,
            MonitoringProperties properties, MeterRegistry metrics) {
        return new Monitoring(runner, clock, new Backlog(), events, new RateMonitor(versions), reconciliation, properties.rateWindow(),
                properties.rateAlert(), metrics);
    }

    @Bean
    SchedulingConfigurer monitoringSchedule(Monitoring monitoring, MonitoringProperties properties) {
        return registrar -> {
            schedule(registrar, "Measuring queues", properties.interval(), monitoring::measure);
            schedule(registrar, "Checking rates", properties.rateInterval(), monitoring::checkRates);
            schedule(registrar, "Reconciliation", properties.reconciliationInterval(), monitoring::reconcile);
        };
    }

    private static void schedule(ScheduledTaskRegistrar registrar, String what, Duration interval, Runnable work) {
        if (interval.isZero() || interval.isNegative()) {
            LOG.info("{} is off on this server", what);
            return;
        }
        registrar.addFixedDelayTask(new IntervalTask(() -> {
            try {
                work.run();
            } catch (RuntimeException e) {
                LOG.error("{} failed; it will be retried", what, e);
            }
        }, interval, interval.compareTo(MAX_INITIAL_DELAY) > 0 ? MAX_INITIAL_DELAY : interval));
    }
}
