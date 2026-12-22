package org.opengacha.console.catalog;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.opengacha.config.ConfigSource;

/** The example configuration of opengacha-config, plus a banner and shop that are open now. */
final class ExampleBundle {

    static final List<String> EXAMPLES = List.of("catalog.yaml", "currencies.yaml", "acquisition.yaml", "limited_char.yaml",
            "limited_duo.yaml", "limited_spark.yaml", "limited_weapon.yaml", "rewards.yaml", "standard.yaml", "banners.yaml",
            "shop.yaml", "store_products.yaml", "price_catalog.yaml", "jurisdiction_policies.yaml", "campaigns.yaml");

    private ExampleBundle() {}

    static List<ConfigSource> sources() {
        List<ConfigSource> sources = new ArrayList<>();
        for (String name : EXAMPLES) {
            sources.add(read("/opengacha/examples/" + name, name));
        }
        sources.add(read("/opengacha/console/demo.yaml", "demo.yaml"));
        return sources;
    }

    private static ConfigSource read(String resource, String name) {
        try (InputStream in = ExampleBundle.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing resource " + resource);
            }
            return new ConfigSource(name, new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
