package org.opengacha.console;

import com.vaadin.flow.spring.security.VaadinSecurityConfigurer;
import java.time.Clock;
import org.opengacha.common.error.DomainException;
import org.opengacha.console.ui.LoginView;
import org.opengacha.server.staff.BrowserLoginFilter;
import org.opengacha.server.staff.ConsoleSessions;
import org.opengacha.server.staff.StaffAuthentication;
import org.opengacha.server.staff.StaffLogins;
import org.opengacha.server.staff.StaffProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.security.web.context.SecurityContextHolderFilter;

/**
 * Security for {@code /console/**}: the staff logins that are switched on, and a session.
 * It is ordered before the server's token-authenticated API chain, which keeps every other path.
 */
@Configuration(proxyBeanMethods = false)
class ConsoleSecurity {

    private static final Logger LOG = LoggerFactory.getLogger(ConsoleSecurity.class);

    /**
     * The theme stylesheets. With the console mapped to {@code /console/*}, Vaadin loads stylesheets
     * from the context root, where the server's API chain would refuse them.
     */
    @Bean
    @Order(0)
    SecurityFilterChain consoleStylesFilterChain(HttpSecurity http) throws Exception {
        return http.securityMatcher(STYLES)
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .build();
    }

    static final String[] STYLES = {"/aura/**", "/lumo/**", "/console.css"};

    @Bean
    ConfiguredLogin configuredLogin(ConsoleProperties properties) {
        return new ConfiguredLogin(properties);
    }

    @Bean
    @Order(1)
    SecurityFilterChain consoleFilterChain(HttpSecurity http, ConsoleProperties properties, StaffProperties staff, StaffLogins logins, Clock clock)
            throws Exception {
        if (properties.configuredUsers().isEmpty() && logins.onlyLogin(ConfiguredLogin.class)) {
            LOG.warn("Nobody can sign in to /console: add opengacha.console.users or switch on a login under opengacha.staff");
        }
        if (!logins.browser().isEmpty()) {
            if (staff.url() == null) {
                throw new IllegalStateException("opengacha.staff.url is required: " + logins.browser().getFirst().id() + " sends browsers back there");
            }
            http.addFilterBefore(new BrowserLoginFilter(logins, staff.url(), LOGIN, "/console/", member -> new StaffAuthentication(member, clock.instant())),
                    UsernamePasswordAuthenticationFilter.class);
        }
        // only this chain has these sessions; the server's API chains keep their tokens
        return http.securityMatcher("/console/**")
                .authenticationManager(new ProviderManager(new PasswordProvider(logins, clock)))
                .addFilterAfter(new ConsoleSessions(logins, clock, staff.session()), SecurityContextHolderFilter.class)
                .with(VaadinSecurityConfigurer.vaadin(), configurer -> configurer.loginView(LoginView.class, LOGIN))
                .build();
    }

    private static final String LOGIN = "/console/login";

    /** The login form's name and password, for every login that takes them. */
    private record PasswordProvider(StaffLogins logins, Clock clock) implements AuthenticationProvider {

        @Override
        public Authentication authenticate(Authentication form) {
            String address = form.getDetails() instanceof WebAuthenticationDetails details ? details.getRemoteAddress() : "unknown";
            try {
                return new StaffAuthentication(logins.password(form.getName(), String.valueOf(form.getCredentials()), address), clock.instant());
            } catch (DomainException e) {
                throw new BadCredentialsException(e.getMessage(), e);
            }
        }

        @Override
        public boolean supports(Class<?> authentication) {
            return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
        }
    }
}
