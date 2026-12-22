package org.opengacha.server.account;

import org.opengacha.account.Accounts;
import org.opengacha.account.Sessions;
import org.opengacha.common.error.DomainError;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.server.web.RequestRates;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * Stateless bearer-token security. Creating an account, logging in, the account directory,
 * store notifications and health probes are open; everything else needs a session.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, Sessions sessions, Accounts accounts,
            TransactionRunner transactions, RequestRates rates) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, "/accounts", "/accounts/directory", "/sessions").permitAll()
                        .requestMatchers(HttpMethod.POST, "/payments/*/notifications").permitAll() // signed by the store
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/error").permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(new SessionAuthenticationFilter(sessions, player ->
                        transactions.inTransaction(dsl -> accounts.disabled(dsl, player)), rates), AnonymousAuthenticationFilter.class)
                .addFilterBefore(new AddressRateFilter(rates), SessionAuthenticationFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) ->
                        Problems.write(request, response,
                                new DomainError.Unauthenticated("A valid session token is required: Authorization: Bearer <token>"),
                                HttpStatus.UNAUTHORIZED, "Unauthenticated")))
                .build();
    }

    /** There are no username/password users; this also stops Spring Boot from generating one. */
    @Bean
    UserDetailsService noUsers() {
        return username -> {
            throw new UsernameNotFoundException("Password login is not supported");
        };
    }
}
