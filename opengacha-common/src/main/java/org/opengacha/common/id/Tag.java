package org.opengacha.common.id;

/** A tag on a banner, banner type, pity pool or item, such as {@code limited} or {@code weapon}. */
public record Tag(String value) {

    public Tag {
        Slugs.require(value, "Tag");
    }

    @Override
    public String toString() {
        return value;
    }
}
