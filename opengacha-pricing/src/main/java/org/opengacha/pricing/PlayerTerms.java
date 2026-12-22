package org.opengacha.pricing;

import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.config.JurisdictionPoliciesDef.MoneyDisplay;
import org.opengacha.config.JurisdictionPoliciesDef.Policy;

/**
 * What applies to one player now: their jurisdiction's policy, what it and their own choice
 * allow, and what prices are worth to them.
 *
 * @param country the country that chose the policy; null if unknown
 * @param policiesVersion null if no policies are published
 * @param minor whether they are treated as a minor
 * @param optedOut whether they switched paid random rewards off
 * @param paidRandomRewards whether paid currency may pay for pulls, or for currency that could
 * @param paidCurrency whether they may buy paid currency
 * @param prices null if no price catalog is published
 */
public record PlayerTerms(Policy policy, @Nullable String country, @Nullable Integer policiesVersion, boolean minor, boolean optedOut,
        boolean paidRandomRewards, boolean paidCurrency, @Nullable PriceBook prices) {

    /** Whether the player is shown money estimates. */
    public boolean showsEstimates() {
        return policy.moneyEstimate() != MoneyDisplay.OFF;
    }

    /** The money equivalent, whatever the policy says: for records and admins. */
    public Optional<MoneyEstimate> estimate(CurrencyId currency, long amount) {
        return prices == null ? Optional.empty() : prices.estimate(currency, amount);
    }

    /** The money equivalent to tell the player; null if there is none or their policy hides it. */
    public @Nullable MoneyEstimate shown(CurrencyId currency, long amount) {
        return showsEstimates() ? estimate(currency, amount).orElse(null) : null;
    }
}
