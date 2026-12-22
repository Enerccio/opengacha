package org.opengacha.console;

import java.util.Map;
import org.opengacha.server.Migrate;
import org.opengacha.server.OpenGachaApplication;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

/**
 * The server with the web console. It serves the same HTTP API as {@link OpenGachaApplication},
 * plus the console under {@code /console}.
 */
@SpringBootApplication
@Import(OpenGachaApplication.class)
public class OpenGachaConsoleApplication {

    /** Defaults the server's own configuration files cannot hold; any configuration overrides them. */
    static final Map<String, Object> DEFAULTS = Map.of(
            "vaadin.url-mapping", "/console/*",
            "vaadin.launch-browser", "false");

    public static void main(String[] args) {
        if (Migrate.requested(args)) {
            return;
        }
        SpringApplication application = new SpringApplication(OpenGachaConsoleApplication.class);
        application.setDefaultProperties(DEFAULTS);
        application.run(args);
    }
}
