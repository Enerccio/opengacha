package org.opengacha.console;

import com.vaadin.flow.spring.security.VaadinSecurityConfigurer;
import java.util.ArrayList;
import java.util.List;
import org.opengacha.console.ui.LoginView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Security for {@code /console/**}: form login with the configured console users and a session.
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
    @Order(1)
    SecurityFilterChain consoleFilterChain(HttpSecurity http, ConsoleProperties properties) throws Exception {
        List<UserDetails> users = new ArrayList<>();
        for (ConsoleProperties.User user : properties.configuredUsers()) {
            List<String> roles = user.roles() == null || user.roles().isEmpty() ? List.of(Roles.ADMIN) : user.roles();
            // the password is stored encoded, with its {id} prefix
            users.add(User.withUsername(user.name()).password(user.password()).roles(roles.toArray(String[]::new)).build());
        }
        if (users.isEmpty()) {
            LOG.warn("No console users are configured (opengacha.console.users): nobody can sign in to /console");
        }
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(new InMemoryUserDetailsManager(users));
        provider.setPasswordEncoder(PasswordEncoderFactories.createDelegatingPasswordEncoder());
        // only this chain uses these users; the server's API chain keeps its token sessions
        return http.securityMatcher("/console/**")
                .authenticationManager(new ProviderManager(provider))
                .with(VaadinSecurityConfigurer.vaadin(), configurer -> configurer.loginView(LoginView.class, "/console/login"))
                .build();
    }
}
