# opengacha-console

An optional operator console: the OpenGacha server plus a web UI under `/console`, built with Vaadin Flow. Deploy it in place of `opengacha-server` when you want the UI; the player API is unchanged. The headless server does not depend on this module.

## What it does

- **Import**: load a configuration bundle (upload the YAML files, or import the example bundle) and see what was created, updated, unchanged or deprecated, or why the bundle was refused.
- **Rate tables, Banners, Shops**: the catalog lifecycle. Whoever imported a version cannot approve it, so approval needs a second console user. Publishing a rate table shows the pity compatibility diff and asks for a confirmation when the change is worse for players. Published banners show their state per region, with the kill switch (pause and resume, with a reason).
- **Prices**: price catalog versions with the same lifecycle, and what every price in the game is worth in money on each platform, with any version, plus the least currency left over after buying packs for it.
- **Jurisdictions**: jurisdiction policy versions, and a preview of what a player in a given country, of a given age, would see and may do.
- **Drops**: drop type versions, with the chances of what is inside.
- **Mail campaigns, Promo codes**: approve, publish and cancel campaigns, see how many were claimed, and generate single-use codes (shown once).
- **Approvals**: grants and mail an admin proposed because they are more than one person may give alone, and other rates for a published banner.
- **Events**: what happened, filtered by type, player or operator, and how far the receivers of events are.
- **Staff** (when database users are on): create users, change roles, reset passwords, with a second admin's approval, and disable users at once.
- **Players**: search by ID or display name. A player's page shows the wallet, ledger, items, pulls, shop and store purchases, debts, pity counters and account log. It also lists their mail and drops. Admins can send the player mail or propose it to a second admin, grant through the audited `admin_grant` source, change the account class, jurisdiction and age status, and disable, enable or flag the account.
- **Demo store** (off by default): the player side, played as any player. Create a demo player, buy the configured store products with simulated purchases, refund them to see the clawback policy work, pull on live banners (with their odds), buy from shops, claim mail, redeem codes, open chests and see the collection. Every action goes through the same services as the player API. Simulated purchases are credited as real ones, marked as tests, so never enable the demo store on a server with real players.

## Configuration

```yaml
opengacha:
  console:
    demo-store: false          # true shows the demo store
    users:                     # console sign-in; passwords use Spring Security's {id} encoding
      - name: alice
        password: "{bcrypt}$2a$10$..."
        roles: [ADMIN]         # ADMIN (default), CATALOG, SUPPORT or VIEWER, as in the admin API
```

Admins can also sign in as database users, with a token of your own service, or through Entra ID, Active Directory or CAS: see [docs/staff-login.md](../docs/staff-login.md). With no users and no such login, nobody can sign in and a warning is logged. The console's security applies only to `/console/**`; the player API keeps its own token authentication.

To run it as a program of its own, build it with `-Pproduction` or as a container image: see [docs/operations.md](../docs/operations.md).

## Running it locally

There are two ways: against your own database, which keeps everything between runs, or against throwaway containers, which start empty every time.

### Against your own database (dev profile)

The console adds to the server's `dev` profile, so the database and Valkey settings come from `~/.config/opengacha/application-local.yml` (see the main README). Add the console users there too, two of them, because whoever imports cannot approve:

```yaml
opengacha:
  console:
    users:
      - { name: alice, password: "{noop}<a password>" }
      - { name: bob, password: "{noop}<another password>" }
```

Then start it from the project root:

```bash
./mvnw -pl opengacha-console -am -Pconsole spring-boot:run -Dspring-boot.run.profiles=dev
```

The dev profile turns on the demo store and adds regions `europe` (2), `asia` (3) and `china` (4), which the example bundle uses, next to the server's `dev` region (1). A region's ID and code are permanent once in the database, so the server and the console can share one development database.

### Against throwaway containers

Against throwaway containers, with development users `alice`, `bob` and `viewer` (passwords in `src/test/resources/config/application.yml`) and the demo store enabled:

```bash
./mvnw -pl opengacha-console -am -Pconsole spring-boot:test-run
```

Then open <http://localhost:8080/console>. To try the whole flow:

1. Sign in as `alice` and import the example bundle. It adds a banner (`demo_limited`) and a shop (`demo_shop`) that are open now.
2. Sign out and sign in as `bob`. Approve and publish rate table `limited_char`, then banner `demo_limited` and shop `demo_shop`.
3. Open the demo store, create a demo player, buy premium currency, and pull.
