package org.opengacha.server.staff;

import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.opengacha.admin.PasswordHashing;
import org.opengacha.admin.StaffUsers;
import org.opengacha.common.random.RandomSource;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.admin.AdminRole;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/** The staff logins that the configuration switches on. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(StaffProperties.class)
class StaffConfiguration {

    @Bean
    @ConditionalOnBooleanProperty("opengacha.staff.database.enabled")
    StaffUsers staffUsers(Clock clock, RandomSource random, StaffProperties settings) {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
        PasswordHashing hashing = new PasswordHashing() {
            @Override
            public String hash(String password) {
                return encoder.encode(password);
            }

            @Override
            public boolean matches(String password, String hash) {
                return encoder.matches(password, hash);
            }
        };
        Duration code = settings.database() == null || settings.database().setupCode() == null ? Duration.ofDays(3) : settings.database().setupCode();
        return new StaffUsers(clock, random, hashing, Arrays.stream(AdminRole.values()).map(Enum::name).collect(Collectors.toSet()), code);
    }

    @Bean
    @ConditionalOnBooleanProperty("opengacha.staff.database.enabled")
    DatabaseLogin databaseLogin(TransactionRunner transactions, StaffUsers users) {
        return new DatabaseLogin(transactions, users);
    }

    @Bean
    @ConditionalOnBooleanProperty("opengacha.staff.token-service.enabled")
    TokenServiceLogin tokenServiceLogin(StaffProperties settings, Clock clock) {
        return new TokenServiceLogin(settings.tokenService(), clock);
    }

    @Bean
    @ConditionalOnBooleanProperty("opengacha.staff.entra.enabled")
    EntraLogin entraLogin(StaffProperties settings) {
        return new EntraLogin(settings.entra());
    }

    @Bean
    @ConditionalOnBooleanProperty("opengacha.staff.active-directory.enabled")
    ActiveDirectoryLogin activeDirectoryLogin(StaffProperties settings) {
        return new ActiveDirectoryLogin(settings.activeDirectory());
    }

    @Bean
    @ConditionalOnBooleanProperty("opengacha.staff.cas.enabled")
    CasLogin casLogin(StaffProperties settings) {
        return new CasLogin(settings.cas());
    }

    @Bean
    StaffLogins staffLogins(ObjectProvider<StaffLogin> logins, StringRedisTemplate redis, TransactionRunner transactions, ObjectProvider<StaffUsers> users) {
        List<StaffLogin> all = logins.orderedStream().toList();
        return new StaffLogins(all, new LoginAttempts(redis), transactions, users.getIfAvailable());
    }

    @Bean
    StaffSessions staffSessions(StringRedisTemplate redis, StaffLogins logins, Clock clock, StaffProperties settings) {
        return new StaffSessions(redis, logins, clock, settings.session());
    }
}
