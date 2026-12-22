package org.opengacha.server.rewards;

import org.opengacha.common.error.DomainError;
import org.opengacha.server.account.Problems;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

/**
 * Security for {@code /internal/**}: game services with tokens of their own. Player sessions mean
 * nothing here, and service tokens mean nothing anywhere else.
 */
@Configuration(proxyBeanMethods = false)
class InternalSecurity {

    @Bean
    @Order(10)
    SecurityFilterChain internalFilterChain(HttpSecurity http, RewardsProperties properties) throws Exception {
        return http.securityMatcher("/internal/**")
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests.anyRequest().authenticated())
                .addFilterBefore(properties.tokens().filter(AuthenticatedService::new), AnonymousAuthenticationFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) ->
                        Problems.write(request, response,
                                new DomainError.Unauthenticated("A valid service token is required: Authorization: Bearer <token>"),
                                HttpStatus.UNAUTHORIZED, "Unauthenticated")))
                .build();
    }
}
