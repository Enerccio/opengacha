package org.opengacha.server.admin;

import java.time.Clock;
import org.opengacha.admin.AdminGrants;
import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.PlayerDirectory;
import org.opengacha.admin.RateChanges;
import org.opengacha.catalog.Banners;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.random.RandomSource;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.rewards.Grants;
import org.opengacha.rewards.Mailbox;
import org.opengacha.server.account.Problems;
import org.opengacha.server.staff.StaffLogins;
import org.opengacha.server.staff.StaffSessions;
import org.opengacha.server.staff.StaffTokenFilter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * The admin API's beans, and security for {@code /admin/**} and the actuator: admins with tokens
 * of their own, or signed in through one of the staff logins. Player sessions and service tokens mean nothing here.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AdminProperties.class)
class AdminConfiguration {

    @Bean
    CatalogOverview catalogOverview() {
        return new CatalogOverview();
    }

    @Bean
    PlayerDirectory playerDirectory() {
        return new PlayerDirectory();
    }

    @Bean
    AdminGrants adminGrants(TransactionRunner runner, Clock clock, RandomSource random, Grants grants, Mailbox mailbox) {
        return new AdminGrants(runner, clock, random, grants, mailbox);
    }

    @Bean
    RateChanges rateChanges(Clock clock, RandomSource random, Banners banners) {
        return new RateChanges(clock, random, banners);
    }

    @Bean
    @Order(11)
    SecurityFilterChain adminFilterChain(HttpSecurity http, AdminProperties properties, StaffLogins logins, StaffSessions sessions) throws Exception {
        return http.securityMatcher("/admin/**", "/actuator/**")
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/admin/sessions", "/admin/password").permitAll() // these check a password
                        .requestMatchers(HttpMethod.POST, "/admin/sessions/end").authenticated()
                        .requestMatchers("/admin/staff/**", "/admin/staff-changes/**").hasRole(AdminRole.ADMIN.name())
                        .requestMatchers(HttpMethod.GET).authenticated()
                        .requestMatchers(HttpMethod.POST, "/admin/players/**").hasAnyRole(AdminRole.orAdmin(AdminRole.SUPPORT))
                        .requestMatchers(HttpMethod.POST, "/admin/catalog/**", "/admin/banners/**", "/admin/rate-changes/**", "/admin/campaigns/**")
                        .hasAnyRole(AdminRole.orAdmin(AdminRole.CATALOG))
                        // whoever proposed something may take it back; the controller checks that
                        .requestMatchers(HttpMethod.POST, "/admin/proposals/*/reject").hasAnyRole(AdminRole.orAdmin(AdminRole.SUPPORT))
                        .requestMatchers(HttpMethod.POST, "/admin/proposals/**").hasRole(AdminRole.ADMIN.name())
                        .anyRequest().denyAll())
                .addFilterBefore(properties.tokens().filter(name -> new AuthenticatedAdmin(name, properties.roles(name))),
                        AnonymousAuthenticationFilter.class)
                .addFilterBefore(new StaffTokenFilter(logins, sessions, member -> new AuthenticatedAdmin(member.name(), member.roles())),
                        AnonymousAuthenticationFilter.class)
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> Problems.write(request, response,
                                new DomainError.Unauthenticated("A valid admin token is required: Authorization: Bearer <token>"),
                                HttpStatus.UNAUTHORIZED, "Unauthenticated"))
                        .accessDeniedHandler((request, response, exception) -> Problems.write(request, response,
                                new DomainError.Forbidden("Your role does not allow this"), HttpStatus.FORBIDDEN, "Forbidden")))
                .build();
    }
}
