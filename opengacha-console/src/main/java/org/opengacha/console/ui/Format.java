package org.opengacha.console.ui;

import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.UnorderedList;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.jspecify.annotations.Nullable;
import org.opengacha.common.value.Money;
import org.opengacha.pricing.MoneyEstimate;
import org.opengacha.pricing.PlayerTerms;

/** Text forms the console shows. */
public final class Format {

    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);

    private Format() {}

    /** An instant in UTC to the minute; empty for null. */
    public static String at(@Nullable Instant instant) {
        return instant == null ? "" : AT.format(instant) + " UTC";
    }

    /** Money in its usual decimals, such as {@code 2.66 EUR}. */
    public static String money(Money money) {
        return BigDecimal.valueOf(money.minorUnits(), Math.max(0, money.currency().getDefaultFractionDigits())).toPlainString()
                + " " + money.currency().getCurrencyCode();
    }

    /** The estimate in brackets, or nothing. */
    public static String estimate(@Nullable MoneyEstimate estimate) {
        return estimate == null ? "" : " (about " + money(estimate.money()) + ")";
    }

    /** What applies to a player, in a sentence or two. */
    public static UnorderedList terms(PlayerTerms terms) {
        return new UnorderedList(
                new ListItem("Policy: " + terms.policy().id() + (terms.policiesVersion() == null ? " (none published)" : " v" + terms.policiesVersion())
                        + ", from country " + (terms.country() == null ? "unknown" : terms.country())
                        + (terms.minor() ? "; treated as a minor" : "")),
                new ListItem("Money estimates: " + (terms.prices() == null ? "none, no price catalog is published"
                        : (terms.showsEstimates() ? "shown" : "hidden") + ", in " + terms.prices().moneyCurrency())),
                new ListItem("Buying paid currency: " + (terms.paidCurrency() ? "allowed" : "not allowed")),
                new ListItem("Pulls with paid currency: " + (terms.paidRandomRewards() ? "allowed" : terms.optedOut() ? "switched off by the player" : "not allowed")));
    }

    /** What a reward gives, such as {@code 300 premium, 1 × char_aria}. */
    public static String rewards(java.util.List<org.opengacha.rewards.GrantLine> lines) {
        return String.join(", ", lines.stream().map(line -> switch (line) {
            case org.opengacha.rewards.GrantLine.Currency c -> c.amount() + " " + c.currency();
            case org.opengacha.rewards.GrantLine.Item i -> i.copies() + " × " + i.item();
        }).toList());
    }

    public static String orEmpty(@Nullable Object value) {
        return value == null ? "" : value.toString();
    }
}
