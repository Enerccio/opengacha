package org.opengacha.server.payments;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.AccountAdministration;
import org.opengacha.common.random.RandomSource;
import org.opengacha.payments.Payments;
import org.opengacha.payments.Refunds;
import org.opengacha.payments.store.AppleVerifier;
import org.opengacha.payments.store.FakeVerifier;
import org.opengacha.payments.store.GoogleVerifier;
import org.opengacha.payments.store.StoreVerifier;
import org.opengacha.payments.store.StoreVerifiers;
import org.opengacha.payments.store.WebVerifier;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.wallet.Platform;
import org.opengacha.wallet.Wallet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;

/** Wires the enabled stores, crediting, and the background processing of refunds. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaymentsProperties.class)
class PaymentsConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentsConfiguration.class);
    private static final String PREFIX = "opengacha.payments.";
    private static final int BATCH = 200;

    @Bean
    StoreVerifiers storeVerifiers(PaymentsProperties properties, Clock clock) {
        List<StoreVerifier> verifiers = new ArrayList<>();
        var apple = properties.apple();
        if (apple != null) {
            verifiers.add(new AppleVerifier(required(apple.bundleId(), "apple.bundle-id"),
                    certificate(required(apple.rootCertificate(), "apple.root-certificate")), Boolean.TRUE.equals(apple.allowSandbox())));
        }
        var google = properties.google();
        if (google != null) {
            verifiers.add(new GoogleVerifier(new GoogleVerifier.Settings(required(google.packageName(), "google.package-name"),
                    new String(read(required(google.serviceAccountFile(), "google.service-account-file"), "google.service-account-file"),
                            java.nio.charset.StandardCharsets.UTF_8),
                    google.pushAudience(), google.pushEmail(), Boolean.TRUE.equals(google.allowTest())), clock));
            if (google.pushAudience() == null) {
                LOG.warn("Google Play notifications are refused, so refunds go unnoticed: set {}google.push-audience and push-email", PREFIX);
            }
        }
        if (properties.web() != null) {
            verifiers.add(new WebVerifier(required(properties.web().secret(), "web.secret")));
        }
        if (properties.fakes()) {
            LOG.warn("Fake stores are enabled: anyone can credit themselves purchases. Never use this in production.");
            for (Platform platform : List.of(Platform.APPLE, Platform.GOOGLE, Platform.WEB)) {
                if (verifiers.stream().noneMatch(verifier -> verifier.platform() == platform)) {
                    verifiers.add(new FakeVerifier(platform));
                }
            }
        }
        return new StoreVerifiers(verifiers);
    }

    @Bean
    Payments payments(Clock clock, RandomSource random, Wallet wallet) {
        return new Payments(clock, random, wallet);
    }

    @Bean
    Refunds refunds(TransactionRunner runner, Clock clock, Wallet wallet, AccountAdministration accounts, PaymentsProperties properties) {
        return new Refunds(runner, clock, wallet, accounts, properties.policy());
    }

    @Bean
    SchedulingConfigurer refundSchedule(Refunds refunds, PaymentsProperties properties) {
        Duration interval = properties.interval();
        return registrar -> {
            if (interval.isZero() || interval.isNegative()) {
                LOG.info("Refunds are not processed on this server ({}process-interval is {})", PREFIX, interval);
                return;
            }
            registrar.addFixedDelayTask(() -> run(refunds), interval);
        };
    }

    private static void run(Refunds refunds) {
        try {
            while (refunds.processDue(BATCH, (event, failure) ->
                    LOG.error("Refund event {} failed; it will be retried", event, failure)) == BATCH) {
                // more are waiting
            }
            while (refunds.runGrace(BATCH) == BATCH) {
                // more are waiting
            }
        } catch (RuntimeException e) {
            LOG.error("Processing refunds failed; it will be retried", e);
        }
    }

    private static String required(@Nullable String value, String key) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(PREFIX + key + " is required to enable this store");
        }
        return value;
    }

    private static byte[] read(String file, String key) {
        try {
            return Files.readAllBytes(Path.of(file));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + PREFIX + key + ": " + file, e);
        }
    }

    private static X509Certificate certificate(String file) {
        try {
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(read(file, "apple.root-certificate")));
        } catch (CertificateException e) {
            throw new IllegalStateException(PREFIX + "apple.root-certificate is not a certificate: " + file, e);
        }
    }
}
