package org.opengacha.server.web;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

/**
 * How much one caller may ask for, under {@code opengacha.limits}.
 *
 * @param playerRequestsPerMinute requests of one player, over all servers; 600 if omitted, 0 for no
 *     limit. Store receipts do not count: what was paid for is always credited
 * @param addressRequestsPerMinute account creations and logins from one IP address, over all
 *     servers; no limit if omitted. Behind a proxy, set {@code server.forward-headers-strategy} first,
 *     or everybody shares the proxy's address
 * @param bodySize the largest JSON body; 1 MB if omitted
 * @param importSize the largest configuration bundle for {@code /admin/catalog/import}; 16 MB if omitted
 */
@ConfigurationProperties("opengacha.limits")
public record LimitsProperties(@Nullable Integer playerRequestsPerMinute, @Nullable Integer addressRequestsPerMinute, @Nullable DataSize bodySize,
        @Nullable DataSize importSize) {

    int perPlayer() {
        return playerRequestsPerMinute == null ? 600 : playerRequestsPerMinute;
    }

    int perAddress() {
        return addressRequestsPerMinute == null ? 0 : addressRequestsPerMinute;
    }

    long body() {
        return (bodySize == null ? DataSize.ofMegabytes(1) : bodySize).toBytes();
    }

    long imported() {
        return (importSize == null ? DataSize.ofMegabytes(16) : importSize).toBytes();
    }
}
