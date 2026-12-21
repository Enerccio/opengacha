package org.opengacha.console;

import org.opengacha.server.TestcontainersConfiguration;
import org.springframework.boot.SpringApplication;

/**
 * Runs the console against throwaway local containers, with the development settings in
 * src/test/resources/config/application.yml (regions, console users, the demo store).
 * Start it from the project root with: ./mvnw -pl opengacha-console -am -Pconsole spring-boot:test-run,
 * then open http://localhost:8080/console
 */
public class TestOpenGachaConsoleApplication {

    public static void main(String[] args) {
        SpringApplication.from(OpenGachaConsoleApplication::main)
                .with(TestcontainersConfiguration.class)
                .run(args);
    }
}
