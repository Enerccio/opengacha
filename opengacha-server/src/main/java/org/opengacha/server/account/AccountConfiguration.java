package org.opengacha.server.account;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.opengacha.account.AccountAdministration;
import org.opengacha.account.Accounts;
import org.opengacha.account.DevIdentityVerifier;
import org.opengacha.account.IdentityVerifier;
import org.opengacha.account.IdentityVerifiers;
import org.opengacha.account.SessionStore;
import org.opengacha.account.Sessions;
import org.opengacha.common.random.RandomSource;
import org.opengacha.server.config.OpenGachaProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Wires accounts and sessions. Identity providers are {@link IdentityVerifier} beans; the
 * {@code dev} provider is added only when {@code opengacha.auth.dev-identities} is true.
 */
@Configuration(proxyBeanMethods = false)
class AccountConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(AccountConfiguration.class);

    @Bean
    Accounts accounts(Clock clock, RandomSource random) {
        return new Accounts(clock, random);
    }

    @Bean
    AccountAdministration accountAdministration(Clock clock) {
        return new AccountAdministration(clock);
    }

    @Bean
    SessionStore sessionStore(StringRedisTemplate redis) {
        return new ValkeySessionStore(redis);
    }

    @Bean
    Sessions sessions(SessionStore store, Clock clock, OpenGachaProperties properties) {
        return new Sessions(store, clock, properties.sessionTtl());
    }

    @Bean
    IdentityVerifiers identityVerifiers(ObjectProvider<IdentityVerifier> verifiers, OpenGachaProperties properties) {
        List<IdentityVerifier> all = new ArrayList<>(verifiers.orderedStream().toList());
        if (properties.devIdentities()) {
            LOG.warn("The 'dev' identity provider is enabled: anyone can log in as anyone. Never use this in production.");
            all.add(new DevIdentityVerifier());
        }
        if (all.isEmpty()) {
            LOG.warn("No identity providers are enabled, so nobody can log in. Add an IdentityVerifier bean"
                    + " (or set opengacha.auth.dev-identities for development).");
        }
        return new IdentityVerifiers(all);
    }
}
