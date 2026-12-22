package org.opengacha.designer;

import java.util.Map;
import org.opengacha.designer.workspace.Workspace;
import org.opengacha.designer.workspace.WorkspaceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * The config designer. Runs on the designer's own computer, next to a checkout of the
 * configuration; it has no login, so it only listens on this computer unless told otherwise.
 */
@SpringBootApplication
@EnableConfigurationProperties(DesignerProperties.class)
public class OpenGachaDesignerApplication {

    private static final Logger LOG = LoggerFactory.getLogger(OpenGachaDesignerApplication.class);

    static final Map<String, Object> DEFAULTS = Map.of(
            "server.address", "127.0.0.1",
            "server.port", "8091",
            "vaadin.launch-browser", "false");

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(OpenGachaDesignerApplication.class);
        application.setDefaultProperties(DEFAULTS);
        application.run(args);
    }

    @Bean
    Workspace workspace(DesignerProperties properties) {
        Workspace workspace = new Workspace();
        if (properties.bundle() != null) {
            try {
                workspace.open(properties.bundle());
            } catch (WorkspaceException e) {
                LOG.warn("{}; open another bundle in the browser", e.getMessage());
            }
        }
        return workspace;
    }

    @Bean
    HostFilter hostFilter(DesignerProperties properties) {
        return new HostFilter(properties.allowedHosts());
    }
}
