package org.opengacha.catalog;

/** Lifecycle of a rate table version or a banner definition (design §9.1). */
public enum VersionState {
    /** Editable; a new import replaces it. */
    DRAFT,
    /** Checked by a second person; waits for publish. Editing it makes it a draft again. */
    APPROVED,
    /** Frozen forever. */
    PUBLISHED
}
