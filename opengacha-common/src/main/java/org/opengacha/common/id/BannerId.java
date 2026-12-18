package org.opengacha.common.id;

/** Catalog identifier of a banner. */
public record BannerId(String value) {

    public BannerId {
        Slugs.require(value, "Banner ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
