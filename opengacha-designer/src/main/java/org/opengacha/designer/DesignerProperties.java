package org.opengacha.designer;

import java.nio.file.Path;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code opengacha.designer}.
 *
 * @param bundle the directory to open at the start; it can be chosen in the browser too
 * @param allowedHosts host names browsers may use to reach the designer
 */
@ConfigurationProperties("opengacha.designer")
public record DesignerProperties(@Nullable Path bundle, @Nullable Set<String> allowedHosts) {

    static final Set<String> THIS_COMPUTER = Set.of("localhost", "127.0.0.1", "::1", "[::1]", "0:0:0:0:0:0:0:1", "[0:0:0:0:0:0:0:1]");

    @Override
    public Set<String> allowedHosts() {
        return allowedHosts == null || allowedHosts.isEmpty() ? THIS_COMPUTER : allowedHosts;
    }
}
