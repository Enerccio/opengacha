package org.opengacha.common.id;

/** Identifier of a banner type, which decides the pity pool its banners share. */
public record BannerTypeId(String value) {

    public BannerTypeId {
        Slugs.require(value, "Banner type ID");
    }

    @Override
    public String toString() {
        return value;
    }
}
