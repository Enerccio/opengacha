package org.opengacha.server.account;

import java.util.LinkedHashMap;
import java.util.Map;
import org.opengacha.account.Sessions;
import org.opengacha.server.web.RequestLogContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stateless bearer-token security. Creating an account, logging in, the account directory and
 * health probes are open; everything else needs a session.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, Sessions sessions) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, "/accounts", "/accounts/directory", "/sessions").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/error").permitAll()
                        .anyRequest().authenticated())
                .addFilterBefore(new SessionAuthenticationFilter(sessions), AnonymousAuthenticationFilter.class)
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) -> {
                    // the same RFC 9457 shape as DomainExceptionHandler produces
                    Map<String, Object> problem = new LinkedHashMap<>();
                    problem.put("type", "urn:opengacha:error:unauthenticated");
                    problem.put("title", "Unauthenticated");
                    problem.put("status", HttpStatus.UNAUTHORIZED.value());
                    problem.put("detail", "A valid session token is required: Authorization: Bearer <token>");
                    problem.put("instance", request.getRequestURI());
                    problem.put("code", "unauthenticated");
                    String requestId = RequestLogContext.requestId();
                    if (requestId != null) {
                        problem.put("requestId", requestId);
                    }
                    response.setStatus(HttpStatus.UNAUTHORIZED.value());
                    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    response.getWriter().write(JSON.writeValueAsString(problem));
                }))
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
