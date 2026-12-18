# opengacha-account

Player accounts: creation in a region, login identities, sessions, account class and age status
(design §11.5, §13.4, §14.2).

## Accounts

```java
Accounts accounts = new Accounts(clock, random);
Account account = runner.inTransaction(dsl -> accounts.create(dsl, region, identity, "Alice", "DE"));
accounts.findByIdentity(dsl, identity, region);   // the identity's account in one region
accounts.directory(dsl, identity);                // its accounts in every region (§14.3)
```

- An account belongs to **one region for good**. Its player ID embeds the region in the top bits
  and a **random** 48-bit region-local number, so IDs reveal neither order nor count. A collision
  is retried.
- A login identity owns **at most one account per region**; one person can have accounts in
  several regions, each with its own economy.
- More identities can be linked to an account (`link`), e.g. a second platform login. Links are
  append-only.
- Players change their own display name (1 to 32 characters, no control or formatting characters)
  and declare their age **once**, while it is unknown. Corrections go through support.

## Logging in

OpenGacha stores **no passwords**. An `IdentityVerifier` checks a credential from an identity
provider (for example a signed token from a platform login) and returns the provider's stable ID
for the person: a `LoginIdentity(provider, subject)`. Games add their providers as verifiers.

`DevIdentityVerifier` (provider `dev`) trusts any credential as the subject. It is for local
development and tests only: anyone can log in as anyone with it.

## Sessions

`Sessions.issue` returns a token `ogs_` + 32 random bytes from `SecureRandom`, always, whatever
random source the rest of the server uses. Only the token's SHA-256 is stored, in a `SessionStore`
(Valkey in the server, `InMemorySessionStore` for tests), with the session's lifetime as its expiry.
Sessions are not source-of-truth data: losing them only means logging in again.
`revoke` ends one session, `revokeAll` every session of a player.

## Account class, age status, jurisdiction

`AccountAdministration` makes admin changes, each logged in the append-only `account_change` table
with actor and reason:

| Change | Notes |
|---|---|
| `changeClass` | `PLAYER`, `TESTER`, `STREAMER`, `STAFF`. Only reports and admin limits depend on it, never rates or gameplay; the player API never shows it. |
| `setAgeStatus` | `UNKNOWN`, `MINOR`, `ADULT`, plus guardian consent, which is cleared for anyone not a minor. |
| `setJurisdiction` | ISO 3166-1 alpha-2 country of the player's legal home; not the server region (§14.1). |

Mutating methods take a `PlayerTransaction`, so they run under the player's row lock.

## HTTP API (opengacha-server)

| Request | Auth | Does |
|---|---|---|
| `POST /accounts` `{provider, credential, region, display_name?, jurisdiction?}` | open | Creates the account and logs in: `201 {token, expires_at, account}` |
| `POST /sessions` `{provider, credential, region}` | open | Logs in; `404` if the identity has no account in that region |
| `POST /accounts/directory` `{provider, credential}` | open | `{accounts: [{region, player_id}]}` |
| `GET /me` | bearer | The account |
| `PATCH /me` `{display_name?, age_status?}` | bearer | Renames; declares the age once |
| `DELETE /sessions/current` | bearer | Logs out |
| `DELETE /sessions` | bearer | Logs out everywhere |

Send the token as `Authorization: Bearer <token>`. Player IDs are JSON strings: they use 63 bits,
more than a JavaScript number holds exactly. Errors are RFC 9457 problems; a missing or invalid
token is `401` with `code: unauthenticated`.

Server settings:

```yaml
opengacha:
  auth:
    session-ttl: 30d          # optional
    dev-identities: false     # the dev provider; the dev profile and tests turn it on
```
