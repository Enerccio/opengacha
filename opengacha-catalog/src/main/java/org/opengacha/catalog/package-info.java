/**
 * The catalog: configuration stored in the database with the lifecycle of design §9.
 *
 * <p>{@link org.opengacha.catalog.CatalogImport} stores a configuration bundle as drafts.
 * {@link org.opengacha.catalog.RateTableVersions} approves and publishes rate table versions,
 * which are then frozen as self-contained snapshots. {@link org.opengacha.catalog.Banners}
 * publishes banners per region, binds them to published versions, and answers "what does this
 * banner look like in region R at time T" for the pull transaction.
 *
 * <p>Every method takes the {@code DSLContext} of a transaction the caller runs, so several
 * catalog changes can commit or roll back together.
 */
@NullMarked
package org.opengacha.catalog;

import org.jspecify.annotations.NullMarked;
