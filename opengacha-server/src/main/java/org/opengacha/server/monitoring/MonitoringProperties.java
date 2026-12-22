package org.opengacha.server.monitoring;

import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Checks this server runs, under {@code opengacha.monitoring}. An interval of 0 switches one off here.
 *
 * @param interval how often queue lengths are measured; 1 minute if omitted
 * @param rateInterval how often pulls are compared with their odds; 10 minutes if omitted
 * @param rateWindow the pulls that are compared; the last 24 hours if omitted
 * @param rateAlert from how many standard deviations on it is an error in the log; 6 if omitted
 * @param reconciliationInterval how often all balances are compared with the ledger; daily if omitted
 */
@ConfigurationProperties("opengacha.monitoring")
record MonitoringProperties(@Nullable Duration interval, @Nullable Duration rateInterval, @Nullable Duration rateWindow,
        @Nullable Double rateAlert, @Nullable Duration reconciliationInterval) {

    MonitoringProperties {
        interval = interval == null ? Duration.ofMinutes(1) : interval;
        rateInterval = rateInterval == null ? Duration.ofMinutes(10) : rateInterval;
        rateWindow = rateWindow == null ? Duration.ofHours(24) : rateWindow;
        rateAlert = rateAlert == null ? 6.0 : rateAlert;
        reconciliationInterval = reconciliationInterval == null ? Duration.ofDays(1) : reconciliationInterval;
    }
}
