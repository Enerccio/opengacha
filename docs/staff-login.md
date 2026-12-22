# Staff login

How operators sign in to the console and the admin API. Players are a different matter: they log in through an [identity provider](../opengacha-account/README.md).

Every login is off until you switch it on, and you can use several at once. Users listed in the configuration (`opengacha.admin.users`, `opengacha.console.users`) always work.

| Login | Console | Admin API |
|---|---|---|
| [Users in the database](#users-in-the-database) | name and password | `POST /admin/sessions` |
| [Your own token service](#your-own-token-service) | a token | the token as a bearer token |
| [Microsoft Entra ID](#microsoft-entra-id) | a button | an Entra access token as a bearer token |
| [Active Directory](#active-directory) | name and password | `POST /admin/sessions` |
| [CAS](#cas) | a button | no |

Roles are the same everywhere: `VIEWER`, `SUPPORT`, `CATALOG` and `ADMIN` ([what they may do](../opengacha-admin/README.md#admin-api-opengacha-server)). Somebody without a role does not get in.

**One person, one name.** Approvals need two people, and people are told apart by name. If someone can sign in in two ways, both must give the same name, or they could approve their own work. Names are lower case. `domain` removes the end of a name, so `Alice@corp.example.com` becomes `alice`.

```yaml
opengacha:
  staff:
    session: 8h                           # how long a sign-in lasts
    url: https://admin.example.com        # the console as browsers see it; needed for Entra and CAS
```

After 10 wrong passwords for a name from one address, that address has to wait up to 15 minutes. An address, or a name from all addresses, gets 100. Behind a proxy this needs `OPENGACHA_FORWARD_HEADERS`, see [operations.md](operations.md).

## Users in the database

```yaml
opengacha:
  staff:
    database:
      enabled: true
      setup-code: 3d                      # how long a new user has to choose a password
```

Admins manage users in the console under Staff, or with the API. One admin asks for a new user, other roles or a password reset, and a second admin approves it. Otherwise one admin could create their own second person. Disabling somebody takes one admin and works at once.

The approver gets a setup code to pass on. The user chooses a password with it on the sign-in page ("Set or change a password") or with `POST /admin/password`. The first two admins have to come from the configuration or another login; you can remove them from there afterwards.

## Your own token service

For a service of yours that already knows who somebody is. OpenGacha asks it about each token:

```
POST <url>
Authorization: Bearer <secret>
{"token": "..."}
```

It answers 200 with `{"name": "alice", "roles": ["ADMIN"]}`, or 401, 403 or 404 for a token it does not accept.

```yaml
opengacha:
  staff:
    token-service:
      enabled: true
      url: https://auth.example.com/check
      secret: ${OPENGACHA_TOKEN_SERVICE_SECRET}
      cache: 1m                           # a revoked token works for this long at most
      timeout: 5s
      roles: { admin: [ops-leads], viewer: [everyone] }   # if left out, the service uses our role names
```

## Microsoft Entra ID

1. Register an application in your tenant, with the redirect address `https://admin.example.com/console/login/callback/entra` (type Web) and a client secret.
2. Add app roles, such as `OpenGacha.Admin`, and assign people or groups to them. Group IDs work too, if the application is set to put groups into tokens.
3. For the admin API, also expose an API scope and set the application to version 2 access tokens. Scripts then send an access token for that scope. Tokens without a user are refused.

```yaml
opengacha:
  staff:
    entra:
      enabled: true
      tenant: 00000000-0000-0000-0000-000000000000
      client-id: 00000000-0000-0000-0000-000000000000
      client-secret: ${OPENGACHA_ENTRA_SECRET}
      domain: example.com
      roles: { admin: [OpenGacha.Admin], support: [OpenGacha.Support] }
```

## Active Directory

```yaml
opengacha:
  staff:
    active-directory:
      enabled: true
      domain: corp.example.com
      url: ldaps://dc1.corp.example.com
      root-dn: dc=corp,dc=example,dc=com  # optional
      roles: { admin: [Game Admins], support: [Game Support] }   # groups by common name
```

Only groups the user is directly in count, not groups within groups. The server's certificate must be trusted by Java. `plain-text: true` allows `ldap://`, which sends passwords unencrypted.

## CAS

Needs protocol version 3. Allow the service address `https://admin.example.com/console/login/callback/cas` with any query.

```yaml
opengacha:
  staff:
    cas:
      enabled: true
      server: https://sso.example.com/cas
      label: Sign in with your work account
      attribute: memberOf                 # holds the user's roles or groups
      roles: { catalog: [game-designers] }
```

## When a sign-in ends

After `session`, or when the user signs out. A database user's sessions also end when the user is disabled or changed. The other logins are not asked again during a session, so somebody you remove there stays signed in until it ends. Bearer tokens of your token service and Entra are checked on every request.

## Another login

Implement `StaffLogin.Password`, `StaffLogin.Token` or `StaffLogin.Browser` (package `org.opengacha.server.staff`) and register it as a Spring bean. The console and the admin API pick it up.
