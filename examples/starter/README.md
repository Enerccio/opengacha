# Starter game

A small complete game to try OpenGacha with, or to start your own from: [game.yaml](game.yaml) has one limited banner with soft and hard pity and a 50/50, duplicates that turn into a shop currency, a shop, and a welcome mail.

Start the server, its web console, Postgres and Valkey. The first build takes a few minutes:

```bash
docker compose -f examples/starter/compose.yaml up --build --detach --wait
```

Then import the game, publish it and make the first ten-pull (needs `curl` and `jq`):

```bash
examples/starter/play.sh
```

Or do it by hand in the console at <http://localhost:8080/console>. Sign in as `alice` (password `starter-alice`) to import `game.yaml`, then as `bob` (`starter-bob`) to approve and publish it: the rate table first, then the banner, the shop and the mail. The demo store plays the player's side.

To use another port, set `OPENGACHA_PORT` for the first command and `OPENGACHA_URL=http://localhost:<port>` for the second.

This stops it and deletes its data:

```bash
docker compose -f examples/starter/compose.yaml down --volumes
```

The logins, passwords and tokens here are public. For a real server, see [docs/operations.md](../../docs/operations.md).
