package org.opengacha.console;

import org.opengacha.admin.CatalogOverview;
import org.opengacha.admin.PlayerDirectory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The console's own beans; everything else comes from the server. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ConsoleProperties.class)
class ConsoleConfiguration {

    @Bean
    CatalogOverview catalogOverview() {
        return new CatalogOverview();
    }

    @Bean
    PlayerDirectory playerDirectory() {
        return new PlayerDirectory();
    }
}
