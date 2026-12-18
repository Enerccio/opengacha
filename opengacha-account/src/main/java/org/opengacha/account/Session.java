package org.opengacha.account;

import java.time.Instant;
import org.opengacha.common.id.PlayerId;

/** A logged-in session of one account. */
public record Session(PlayerId player, LoginIdentity identity, Instant issuedAt, Instant expiresAt) {}
