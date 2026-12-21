package org.opengacha.server.config;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.disclosure.Disclosure;
import org.opengacha.common.id.RegionId;
import org.opengacha.persistence.region.Region;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OpenGacha's own settings, under the {@code opengacha} prefix.
 *
 * <pre>
 * opengacha:
 *   regions:
 *     - id: 1
 *       code: europe
 *       timezone: Europe/Berlin
 *       daily-reset: "04:00"
 *   auth:
 *     session-ttl: 30d
 *     dev-identities: false
 * </pre>
 */
@ConfigurationProperties("opengacha")
public record OpenGachaProperties(
        @Nullable List<RegionProperties> regions,
        @Nullable AuthProperties auth,
        @Nullable WalletProperties wallet,
        @Nullable GachaProperties gacha) {

    /** Default session lifetime. */
    public static final Duration DEFAULT_SESSION_TTL = Duration.ofDays(30);

    /**
     * Logging in.
     *
     * @param sessionTtl how long a session token stays valid; 30 days if omitted
     * @param devIdentities enables the {@code dev} identity provider, which lets anyone log in as
     *     anyone: local development and tests only
     */
    public record AuthProperties(@Nullable Duration sessionTtl, @Nullable Boolean devIdentities) {}

    public Duration sessionTtl() {
        return auth == null || auth.sessionTtl() == null ? DEFAULT_SESSION_TTL : auth.sessionTtl();
    }

    public boolean devIdentities() {
        return auth != null && Boolean.TRUE.equals(auth.devIdentities());
    }

    public static final Duration DEFAULT_EXPIRING_SOON = Duration.ofDays(7);
    public static final Duration DEFAULT_EXPIRY_INTERVAL = Duration.ofMinutes(5);

    /**
     * Currencies.
     *
     * @param expiringSoon how far ahead the wallet API reports currency as expiring soon; 7 days if
     *     omitted
     * @param expiryInterval how often this server expires lots past their expiry; 5 minutes if
     *     omitted, 0 to leave it to other servers. Safe to run on every server at once.
     */
    public record WalletProperties(@Nullable Duration expiringSoon, @Nullable Duration expiryInterval) {}

    public Duration expiringSoon() {
        return wallet == null || wallet.expiringSoon() == null ? DEFAULT_EXPIRING_SOON : wallet.expiringSoon();
    }

    /**
     * The gacha.
     *
     * @param disclosureFunding how a typical pull is paid for, by funding source (such as
     *     {@code premium_paid: 160}), when computing odds disclosures: reward rules that depend on
     *     funding are disclosed for this case. Empty if omitted: such rules are disclosed as not
     *     applying.
     * @param maxExactStates the most pity states a rate table may have for its long-run rates to be
     *     solved exactly (default 250,000); larger tables are refused at import unless they declare
     *     {@code long_run_rates: simulated}
     * @param simulatedPlayers players simulated for such tables (default 2,000)
     * @param simulatedPullsPerPlayer pulls per simulated player (default 2,000; raised past the worst case)
     */
    public record GachaProperties(
            @Nullable Map<String, Long> disclosureFunding,
            @Nullable Long maxExactStates,
            @Nullable Integer simulatedPlayers,
            @Nullable Integer simulatedPullsPerPlayer) {}

    public Map<String, Long> disclosureFunding() {
        return gacha == null || gacha.disclosureFunding() == null ? Map.of() : gacha.disclosureFunding();
    }

    /** The state limit and simulation size for odds disclosures. */
    public Disclosure.Options disclosureOptions() {
        Disclosure.Options defaults = Disclosure.Options.DEFAULT;
        if (gacha == null) {
            return defaults;
        }
        return new Disclosure.Options(
                gacha.maxExactStates() == null ? defaults.maxStates() : gacha.maxExactStates(),
                gacha.simulatedPlayers() == null ? defaults.players() : gacha.simulatedPlayers(),
                gacha.simulatedPullsPerPlayer() == null ? defaults.pullsPerPlayer() : gacha.simulatedPullsPerPlayer());
    }

    public Duration expiryInterval() {
        return wallet == null || wallet.expiryInterval() == null ? DEFAULT_EXPIRY_INTERVAL : wallet.expiryInterval();
    }

    private static final DateTimeFormatter HOURS_MINUTES = DateTimeFormatter.ofPattern("HH:mm");
    private static final String DEFAULT_DAILY_RESET = "04:00";

    /**
     * One server region as written in configuration.
     *
     * @param id numeric region ID, 1 to 32767; it is embedded in player IDs and can never change
     * @param code short name, e.g. {@code europe}; can never change either
     * @param timezone IANA zone ID, e.g. {@code Europe/Berlin}
     * @param dailyReset local time of the daily reset as {@code HH:mm}; 04:00 if omitted
     */
    public record RegionProperties(
            @Nullable Integer id, @Nullable String code, @Nullable String timezone, @Nullable String dailyReset) {}

    /**
     * The configured regions, validated.
     *
     * @throws IllegalStateException with a message naming the faulty setting
     */
    public List<Region> validatedRegions() {
        if (regions == null || regions.isEmpty()) {
            throw new IllegalStateException(
                    "No regions configured. Add at least one under 'opengacha.regions' (id, code, timezone).");
        }
        List<Region> result = new ArrayList<>();
        for (int i = 0; i < regions.size(); i++) {
            result.add(toRegion(regions.get(i), "opengacha.regions[" + i + "]"));
        }
        return List.copyOf(result);
    }

    private static Region toRegion(RegionProperties properties, String path) {
        if (properties.id() == null) {
            throw new IllegalStateException(path + ".id is required");
        }
        if (properties.code() == null) {
            throw new IllegalStateException(path + ".code is required");
        }
        if (properties.timezone() == null) {
            throw new IllegalStateException(path + ".timezone is required");
        }
        String dailyReset = properties.dailyReset() != null ? properties.dailyReset() : DEFAULT_DAILY_RESET;
        try {
            return new Region(
                    new RegionId(properties.id()),
                    properties.code(),
                    ZoneId.of(properties.timezone()),
                    LocalTime.parse(dailyReset, HOURS_MINUTES));
        } catch (DateTimeParseException e) {
            throw new IllegalStateException(path + ".daily-reset must be HH:mm, got: " + dailyReset, e);
        } catch (DateTimeException e) {
            throw new IllegalStateException(
                    path + ".timezone is not a known time zone: " + properties.timezone(), e);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(path + " is invalid: " + e.getMessage(), e);
        }
    }
}
