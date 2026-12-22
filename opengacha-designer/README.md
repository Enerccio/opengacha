# opengacha-designer

An optional local web app for preparing configuration. It edits the YAML files of a bundle in place, checks them as the import does, and shows what a rate table means for players.

It is a tool for the designer's own computer, not part of a server. It has no database, no login and no state of its own, and it can't publish. Its changes reach players the usual way: review in version control, import, a second person's approval, publish.

## Running it

It needs Java 25. From the project root:

```bash
./mvnw -pl opengacha-designer -am spring-boot:run
```

Then open <http://localhost:8091> and choose the directory with your YAML files, or let it create the example bundle in an empty one. To open a directory at the start, set `OPENGACHA_DESIGNER_BUNDLE=/path/to/game-config`.

To give it to somebody without the source, build a jar and start it with `java -jar`:

```bash
./mvnw -Pproduction -pl opengacha-designer -am package -DskipTests
```

## What it does

- **Files and problems**: every problem the import would report, with a link to where it is; the files as text; what saving would change.
- **Rate tables**: rates in percent with their total, pity with its curve, and what each tier gives. More tabs show the odds page players will see, simulated players (with and without the spark), and the economy: what a featured item costs, what a pull gives back, and what pulls pay for in shops. "New version" copies a table, because published versions never change.
- **Compare**: two versions side by side, or your edits against the saved file, with everything that gets worse for players.
- **Everything else** (banners, items, pools, currencies, pull rewards, shops, campaigns and so on): a list, and a form built from what the file holds. Fields suggest the IDs and values that fit.

## What happens to the files

- Only the values you edit change. Comments, key order and formatting stay, so a change reads as a normal diff. An edit that can't be made that way, such as inside a YAML alias, is refused: make it in the text.
- Nothing is written until you press Save. Files that changed on disk in the meantime, for example after a `git pull`, are not overwritten.
- Comments are not updated: check a comment that repeats a value you changed.
- It reads the `.yaml` and `.yml` files directly in the directory, not those in subdirectories.
- Unsaved edits are kept while the designer runs, also when you close the browser, and are lost when it stops.

## Settings

| Property | Default | |
|---|---|---|
| `opengacha.designer.bundle` | none | The directory to open at the start |
| `server.port` | `8091` | |
| `server.address` | `127.0.0.1` | Only this computer can reach it. Anyone who can reach it can edit files, so keep it that way |
| `opengacha.designer.allowed-hosts` | `localhost` and its addresses | Host names it answers to, against web sites that point their name at your computer |

The odds are computed for the payment you choose under "Pulled on". A server computes them for its own `opengacha.gacha.disclosure-funding`, so choose the same to see the same page.
