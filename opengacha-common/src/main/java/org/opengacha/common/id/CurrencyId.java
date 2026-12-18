package org.opengacha.common.id;

/** Catalog identifier of a currency. */
public record CurrencyId(String value) {

    public CurrencyId {
        Slugs.require(value, "Currency ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
