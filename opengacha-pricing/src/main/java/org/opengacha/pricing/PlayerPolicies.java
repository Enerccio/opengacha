package org.opengacha.pricing;

import java.time.Clock;
import java.util.Currency;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.jooq.DSLContext;
import org.jspecify.annotations.Nullable;
import org.opengacha.account.Account;
import org.opengacha.account.Accounts;
import org.opengacha.account.AgeStatus;
import org.opengacha.catalog.CatalogDocuments;
import org.opengacha.catalog.ShopVersions;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.PlayerId;
import org.opengacha.config.JurisdictionPoliciesDef;
import org.opengacha.config.JurisdictionPoliciesDef.Policy;
import org.opengacha.config.PriceCatalogDef;

/**
 * Works out what applies to a player (design §13.4). The policy follows the account's jurisdiction,
 * or the storefront's country while that is unknown; never the server region. With nothing
 * published nothing is restricted and there are no estimates.
 */
public final class PlayerPolicies {

    private final Clock clock;
    private final Accounts accounts;
    private final CatalogDocuments documents;
    private final ShopVersions shops;

    public PlayerPolicies(Clock clock, Accounts accounts, CatalogDocuments documents, ShopVersions shops) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.documents = Objects.requireNonNull(documents, "documents");
        this.shops = Objects.requireNonNull(shops, "shops");
    }

    public PlayerTerms terms(DSLContext dsl, PlayerId player, MoneyContext context) {
        Account account = accounts.find(dsl, player)
                .orElseThrow(() -> new DomainException(new DomainError.NotFound("Player", player.toString())));
        return terms(dsl, new Subject(account.jurisdiction(), account.storeCountry(), account.ageStatus(), account.guardianConsent(),
                account.paidRandomOptOut()), context);
    }

    /** What decides a player's terms; made up by the console's preview. */
    public record Subject(@Nullable String jurisdiction, @Nullable String storeCountry, AgeStatus age, boolean guardianConsent,
            boolean optedOut) {}

    public PlayerTerms terms(DSLContext dsl, Subject subject, MoneyContext context) {
        JurisdictionPoliciesDef policies = documents.policies(dsl).orElse(null);
        String country = subject.jurisdiction() != null ? subject.jurisdiction() : subject.storeCountry();
        Policy policy = policies == null ? Policy.NONE : policies.forCountry(country);
        boolean minor = subject.age() == AgeStatus.MINOR || subject.age() == AgeStatus.UNKNOWN && policy.unknownAgeIsMinor();
        boolean random = !subject.optedOut() && (!minor || policy.paidRandomRewards().allows(subject.guardianConsent()));
        boolean buying = !minor || policy.paidCurrency().allows(subject.guardianConsent());
        PriceBook prices = documents.prices(dsl)
                .map(catalog -> new PriceBook(catalog, shops.inForce(dsl), policy.estimateMethod(), context.platform(),
                        moneyCurrency(catalog, subject, context), clock.instant()))
                .orElse(null);
        return new PlayerTerms(policy, country, policies == null ? null : policies.version(), minor, subject.optedOut(), random, buying, prices);
    }

    /** What the client says, else the storefront's currency, else the jurisdiction's, else the default; the first one with prices. */
    private static String moneyCurrency(PriceCatalogDef catalog, Subject subject, MoneyContext context) {
        return Stream.of(Optional.ofNullable(context.currency()), currencyOf(subject.storeCountry()), currencyOf(subject.jurisdiction()))
                .flatMap(Optional::stream)
                .filter(currency -> PriceBook.sells(catalog, context.platform(), currency))
                .findFirst()
                .orElse(catalog.defaultCurrency());
    }

    static Optional<String> currencyOf(@Nullable String country) {
        if (country == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(Currency.getInstance(Locale.of("", country))).map(Currency::getCurrencyCode);
        } catch (IllegalArgumentException e) {
            return Optional.empty(); // not a country the JDK knows
        }
    }
}
