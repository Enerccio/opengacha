# opengacha-catalog

The configuration of `opengacha-config`, stored in the database with the lifecycle of design §9:
drafts, approval by a second person, publish-and-freeze, per-region banners, and rate bindings
with their odds disclosure. The pull transaction reads banners and rates from here.

Every method takes the `DSLContext` of a transaction the caller runs, so several changes commit or
roll back together. Refusals are `DomainException`s: `Conflict` (wrong state, frozen data,
unconfirmed unfavourable change), `Forbidden` (no second person), `Validation`, `NotFound`.

```java
CatalogImport importer = new CatalogImport(clock);
RateTableVersions versions = new RateTableVersions(clock);
Banners banners = new Banners(clock, versions, List.of(Funding.of("premium_paid", 160)));

runner.inTransaction(dsl -> importer.importConfig(dsl, ConfigLoader.load(files), alice));
runner.inTransaction(dsl -> { versions.approve(dsl, ref, bob); return null; });
runner.inTransaction(dsl -> versions.publish(dsl, ref, bob, null));       // returns the PityDiff
runner.inTransaction(dsl -> { banners.approve(dsl, banner, bob); banners.publish(dsl, banner, bob); return null; });

BannerView view = banners.view(dsl, banner, region, now).orElseThrow();   // what a pull needs
view.available();          // live in this region and not paused
view.rates().table();      // the bound version, loaded from its snapshot, hash verified
view.bindingId();          // recorded on every pull
```

## Import

`CatalogImport` stores a **bundle**: the complete set of configuration files.

| What | Rule |
|---|---|
| Categories, items | Created or updated. Missing from the bundle → deprecated, never deleted. An item's category and rarity never change. |
| Pity pools | Can gain tags and counters, never lose them: that would drop players' progress. |
| Banner types | Never change: pointing a type at another pool would move players' pity. Make a new type. |
| Rate tables, banners | New → draft. Unchanged → nothing. Changed draft or approved → replaced, draft again. Changed published → refused: publish a new version. |

Everything refused is reported in one conflict, and nothing is stored.

## Rate table versions

`DRAFT → APPROVED → PUBLISHED` (and `reject`: back to draft). The approver can't be the author.
Publishing:

- stores the version as a self-contained snapshot (`ConfigWriter`) with its content hash;
- runs `PityDiff` against the latest earlier published version of the same table; unfavourable
  changes need a confirmation text, stored with the version;
- checks every item of the snapshot against the catalog.

A published version is read back by loading its snapshot and checking the hash, every time it is
read from the database (then cached). A mismatch is an `IllegalStateException`: the stored rates
are not the ones that were published.

## Banners

Banners have the same `DRAFT → APPROVED → PUBLISHED` lifecycle. Approval already checks that the
banner could be published: every region's rate table must be published and use the banner type's
pity pool, and every overlay must name a known region.

Publishing resolves the definition in **every region**: overlays apply and local times become
instants in the region's timezone. Each region gets a `banner_region` row (schedule, enabled, kill
switch) and a first rate binding, effective immediately, with its odds disclosure. A region added
later has no row, so the banner is not offered there.

After publish the definition is frozen. What can change, each with an actor, a reason and a log
entry in `banner_region_change`:

| Operation | Rule |
|---|---|
| `reschedule` | The start only before the banner has started in that region, the end only before it has ended; never into the past. |
| `pause` / `resume` | The kill switch (§9.4), any time. Rates are untouched. |
| `rebind` | To another published version using the same pity pool, from now or later, never retroactive. Needs a second person and a reason; if the change is unfavourable to players, also a confirmation. |

The active binding is the latest with `effective_from <= now`; reverting is binding the old
version again. Every binding keeps the JSON and Markdown disclosure players saw while it was
active, so `disclosures()` is the full disclosure history with date ranges.

## Enforced by the database

Triggers keep published data frozen even for the schema owner: published rate table versions and
banner definitions can't change, only drafts can be deleted, and bindings, banner types and the
change log are append-only. A binding can only point at a published version.
