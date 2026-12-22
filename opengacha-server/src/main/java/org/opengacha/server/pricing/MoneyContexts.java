package org.opengacha.server.pricing;

import java.util.Currency;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.config.StoreProductsDef.Store;
import org.opengacha.pricing.MoneyContext;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * How the player buys currency, from the optional headers {@code X-Store-Platform} (apple, google or
 * web) and {@code X-Price-Currency} (ISO 4217). They only choose which estimate is shown.
 */
public final class MoneyContexts {

    static final String PLATFORM = "X-Store-Platform";
    static final String CURRENCY = "X-Price-Currency";

    private MoneyContexts() {}

    /** The context of the request being handled. */
    public static MoneyContext current() {
        var request = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
        return of(request.getHeader(PLATFORM), request.getHeader(CURRENCY));
    }

    static MoneyContext of(@Nullable String platform, @Nullable String currency) {
        try {
            return new MoneyContext(platform == null || platform.isBlank() ? null : Store.valueOf(platform.strip().toUpperCase(Locale.ROOT)),
                    currency == null || currency.isBlank() ? null : Currency.getInstance(currency.strip().toUpperCase(Locale.ROOT)).getCurrencyCode());
        } catch (IllegalArgumentException e) {
            throw new DomainException(new DomainError.Validation("headers", PLATFORM + " must be apple, google or web, and " + CURRENCY
                    + " an ISO 4217 code such as EUR"));
        }
    }
}
