package org.opengacha.server;

import java.util.Arrays;
import java.util.stream.Stream;
import org.flywaydb.core.Flyway;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;

/** {@code java -jar app.jar migrate}: brings the database up to date and exits, before the servers are updated. */
public final class Migrate {

    @ImportAutoConfiguration({DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class})
    static class Migrations {}

    private static final String ENABLED = "--spring.flyway.enabled=";

    private Migrate() {}

    /** Does it if the first argument asks for it. A failure ends the process with an error. */
    public static boolean requested(String[] args) {
        if (args.length == 0 || !args[0].equals("migrate")) {
            return false;
        }
        try (var context = new SpringApplicationBuilder(Migrations.class).web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off").run(arguments(args))) {
            context.getBean(Flyway.class); // it has run by now; without it nothing was migrated, which must not look like success
        }
        return true;
    }

    /** The servers may have it switched off; here it is the point. */
    private static String[] arguments(String[] args) {
        return Stream.concat(Arrays.stream(args).skip(1).filter(arg -> !arg.startsWith(ENABLED)), Stream.of(ENABLED + "true")).toArray(String[]::new);
    }
}
