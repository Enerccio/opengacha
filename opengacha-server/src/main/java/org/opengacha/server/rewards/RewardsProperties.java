package org.opengacha.server.rewards;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.CampaignDef;
import org.opengacha.server.web.BearerTokens;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Reward sources, under {@code opengacha.rewards}. Everything here is off until it is configured.
 *
 * @param services game services that may use {@code /internal}, by name: {@code quest-server} acts
 *     as the grant source {@code service:quest-server}
 * @param promoCodes single-use codes and the protection against guessing
 * @param notices mail the server writes itself
 * @param jobInterval how often this server closes abandoned drops and sends notices; 1 minute if
 *     omitted, 0 to leave it to other servers
 */
@ConfigurationProperties("opengacha.rewards")
record RewardsProperties(@Nullable Map<String, Service> services, @Nullable PromoCodeSettings promoCodes, @Nullable Notices notices,
        @Nullable Duration jobInterval) {


    /** @param tokenSha256 SHA-256 (hex) of the tokens it may present; two while one replaces the other */
    record Service(@Nullable List<String> tokenSha256) {}

    /**
     * @param key hashes single-use codes; at least 32 characters. Without it only shared codes work
     * @param wrongPerPlayer wrong codes a player may enter per window; 10 if omitted
     * @param wrongPerAddress wrong codes per IP address and window; 100 if omitted
     * @param window how long wrong codes count, and so how long a lockout lasts; 15 minutes if omitted
     */
    record PromoCodeSettings(@Nullable String key, @Nullable Integer wrongPerPlayer, @Nullable Integer wrongPerAddress, @Nullable Duration window) {
        @Override
        public String toString() {
            return "PromoCodeSettings[wrongPerPlayer=" + wrongPerPlayer + ", window=" + window + "]"; // never the key
        }
    }

    record Notices(@Nullable Notice currencyExpiring, @Nullable Notice graceEnding) {}

    /** @param lead how long before; only for {@code currency-expiring}, 3 days if omitted */
    record Notice(@Nullable Duration lead, @Nullable String title, @Nullable String body) {
        CampaignDef.Mail mail(String key) {
            if (title == null || title.isBlank()) {
                throw new IllegalStateException("opengacha.rewards.notices." + key + ".title is required");
            }
            return new CampaignDef.Mail(title, body == null ? "" : body);
        }
    }

    BearerTokens tokens() {
        BearerTokens tokens = new BearerTokens("opengacha.rewards.services");
        if (services != null) {
            services.forEach((name, service) -> tokens.add(name, service.tokenSha256()));
        }
        return tokens;
    }

    PromoCodeSettings promo() {
        PromoCodeSettings p = promoCodes == null ? new PromoCodeSettings(null, null, null, null) : promoCodes;
        return new PromoCodeSettings(p.key() == null || p.key().isBlank() ? null : p.key(), p.wrongPerPlayer() == null ? 10 : p.wrongPerPlayer(),
                p.wrongPerAddress() == null ? 100 : p.wrongPerAddress(), p.window() == null ? Duration.ofMinutes(15) : p.window());
    }

    Duration interval() {
        return jobInterval == null ? Duration.ofMinutes(1) : jobInterval;
    }
}
