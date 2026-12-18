package org.opengacha.catalog;

/** Where a published banner is in its schedule in one region. Pausing is separate. */
public enum BannerStatus {
    /** Not offered in this region. */
    DISABLED,
    /** Not started yet. */
    SCHEDULED,
    /** Running. */
    LIVE,
    /** Over. */
    ENDED
}
