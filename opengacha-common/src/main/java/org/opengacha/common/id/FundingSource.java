package org.opengacha.common.id;

/** Where part of a pull's cost came from, such as {@code premium_paid} or {@code ticket_limited}. */
public record FundingSource(String value) {

    public FundingSource {
        Slugs.require(value, "Funding source");
    }

    @Override
    public String toString() {
        return value;
    }
}
