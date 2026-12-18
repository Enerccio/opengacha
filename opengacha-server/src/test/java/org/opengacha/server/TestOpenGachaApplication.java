package org.opengacha.server;

import org.springframework.boot.SpringApplication;

/**
 * Runs the server against throwaway local containers instead of a configured database.
 * Start it from the IDE, or with: mvn -pl opengacha-server spring-boot:test-run
 */
public class TestOpenGachaApplication {

    public static void main(String[] args) {
        SpringApplication.from(OpenGachaApplication::main)
                .with(TestcontainersConfiguration.class)
                .run(args);
    }
}
