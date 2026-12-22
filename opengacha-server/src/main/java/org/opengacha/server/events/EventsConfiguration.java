package org.opengacha.server.events;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.opengacha.audit.EventLog;
import org.opengacha.audit.EventPublisher;
import org.opengacha.audit.EventSink;
import org.opengacha.persistence.TransactionRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;

/** Wires event delivery. A deployment adds its own receivers as {@link EventSink} beans. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(EventsProperties.class)
class EventsConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(EventsConfiguration.class);
    private static final Duration PURGE_INTERVAL = Duration.ofHours(1);

    @Bean
    EventLog eventLog() {
        return new EventLog();
    }

    @Bean
    EventPublisher eventPublisher(TransactionRunner runner, Clock clock) {
        return new EventPublisher(runner, clock, WebhookSink.MAX_TIMEOUT.multipliedBy(3)); // connecting and answering both have a timeout
    }

    @Bean
    EventDelivery eventDelivery(EventPublisher publisher, List<EventSink> others, EventsProperties properties, Clock clock, MeterRegistry metrics) {
        List<EventSink> sinks = new ArrayList<>(others);
        if (Boolean.TRUE.equals(properties.log())) {
            sinks.add(new LogSink());
        }
        if (properties.webhooks() != null) {
            properties.webhooks().forEach((name, webhook) -> sinks.add(new WebhookSink(name, webhook, clock)));
        }
        return new EventDelivery(publisher, sinks, properties.keep(), metrics);
    }

    @Bean
    SchedulingConfigurer eventsSchedule(EventDelivery delivery, EventsProperties properties) {
        Duration interval = properties.deliveryInterval();
        return registrar -> {
            if (interval.isZero() || interval.isNegative()) {
                LOG.info("Events are not delivered by this server (opengacha.events.interval is {})", interval);
                return;
            }
            registrar.addFixedDelayTask(() -> run("Delivering events", () -> {
                delivery.sequence();
                delivery.deliver();
            }), interval);
            registrar.addFixedDelayTask(() -> run("Deleting old events", delivery::purge), PURGE_INTERVAL);
        };
    }

    private static void run(String what, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            LOG.error("{} failed; it will be retried", what, e);
        }
    }
}
