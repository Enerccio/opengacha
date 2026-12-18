package org.opengacha.server.config;

import java.time.Clock;
import javax.sql.DataSource;
import org.opengacha.common.random.RandomSource;
import org.opengacha.common.random.SecureRandomSource;
import org.opengacha.persistence.IdempotencyStore;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.persistence.region.RegionStore;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Turns the plain-Java building blocks into Spring beans. The domain modules know nothing about
 * Spring; this is the only place they are wired.
 *
 * <p>All database work goes through {@link TransactionRunner}. There is deliberately no Spring
 * transaction management and no shared {@code DSLContext} bean, so nothing can run a query outside
 * an explicit transaction.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(OpenGachaProperties.class)
public class OpenGachaConfiguration {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    RandomSource randomSource() {
        return new SecureRandomSource();
    }

    @Bean
    TransactionRunner transactionRunner(DataSource dataSource) {
        return new TransactionRunner(dataSource);
    }

    @Bean
    IdempotencyStore idempotencyStore(Clock clock) {
        return new IdempotencyStore(clock);
    }

    @Bean
    RegionStore regionStore(Clock clock) {
        return new RegionStore(clock);
    }
}
