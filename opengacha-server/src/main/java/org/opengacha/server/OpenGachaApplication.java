package org.opengacha.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * OpenGacha server entry point.
 *
 * <p>Domain modules stay framework-free; this module wires them into Spring.
 */
@SpringBootApplication
public class OpenGachaApplication {

    public static void main(String[] args) {
        if (Migrate.requested(args)) {
            return;
        }
        SpringApplication.run(OpenGachaApplication.class, args);
    }
}
