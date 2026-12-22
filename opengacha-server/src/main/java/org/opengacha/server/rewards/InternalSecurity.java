package org.opengacha.server.rewards;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.opengacha.common.error.DomainError;
import org.opengacha.server.account.Problems;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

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
                .addFilterBefore(new TokenFilter(properties.tokens()), AnonymousAuthenticationFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) ->
                        Problems.write(request, response,
                                new DomainError.Unauthenticated("A valid service token is required: Authorization: Bearer <token>"),
                                HttpStatus.UNAUTHORIZED, "Unauthenticated")))
                .build();
    }

    /** Looks the token up by its hash, so the comparison tells nothing about a token through its timing. */
    private static final class TokenFilter extends OncePerRequestFilter {

        private static final String BEARER = "Bearer ";

        private final Map<String, String> services;

        TokenFilter(Map<String, String> services) {
            this.services = services;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            String header = request.getHeader("Authorization");
            if (header != null && header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
                String name = services.get(sha256(header.substring(BEARER.length()).strip()));
                if (name != null) {
                    SecurityContextHolder.getContext().setAuthentication(new AuthenticatedService(name));
                }
            }
            chain.doFilter(request, response);
        }

        private static String sha256(String token) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
