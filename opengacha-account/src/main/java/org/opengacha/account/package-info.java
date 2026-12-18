/**
 * Player accounts (design §11.5, §13.4, §14.2).
 *
 * <p>{@link org.opengacha.account.Accounts} creates accounts in a region and finds them by login
 * identity. OpenGacha stores no passwords: an {@link org.opengacha.account.IdentityVerifier} turns
 * a credential from an identity provider into a {@link org.opengacha.account.LoginIdentity}.
 * {@link org.opengacha.account.Sessions} issues opaque session tokens, stored only as hashes in a
 * {@link org.opengacha.account.SessionStore}. {@link org.opengacha.account.AccountAdministration}
 * makes the audited admin changes.
 */
@NullMarked
package org.opengacha.account;

import org.jspecify.annotations.NullMarked;
