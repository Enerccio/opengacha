package org.opengacha.common.id;

/** Identifier of a rate table. Together with a version number it names one frozen table. */
public record RateTableId(String value) {

    public RateTableId {
        Slugs.require(value, "Rate table ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
