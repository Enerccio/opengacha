package org.opengacha.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.opengacha.persistence.jooq.Tables.ACQUISITION;
import static org.opengacha.persistence.jooq.Tables.LEDGER;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opengacha.common.error.DomainError;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.PlayerId;
import org.opengacha.common.id.SourceRef;
import org.opengacha.persistence.TransactionRunner;
import org.opengacha.testing.MutableClock;
import org.opengacha.testing.PersistenceTest;
import org.opengacha.testing.SeededRandom;
import org.opengacha.testing.TestData;
import org.opengacha.wallet.LedgerReason;
import org.opengacha.wallet.SourceType;
import org.opengacha.wallet.Wallet;

@PersistenceTest
class InventoryTest {

    private static final ItemId HERO = new ItemId("hero");
    private static final ItemId STAR_HERO = new ItemId("star_hero");
    private static final ItemId SWORD = new ItemId("sword");
    private static final ItemId ROCK = new ItemId("rock");
    private static final CurrencyId STAR = new CurrencyId("star");

    private TransactionRunner runner;
    private Wallet wallet;
    private Inventory inventory;
    private TestData data;
    private PlayerId player;

    @BeforeEach
    void setUp(TransactionRunner runner, MutableClock clock, TestData data) {
        this.runner = runner;
        this.data = data;
        wallet = new Wallet(clock, new SeededRandom(3));
        inventory = new Inventory(clock, wallet);
        player = data.player();
        data.currency("star", "STANDARD");
        data.category("character", "acq_character");
        data.category("material", "acq_material");
        data.category("nothing", null);
        data.item("hero", "character", 5);
        data.item("star_hero", "character", 5);
        data.item("sword", "character", 4);
        data.item("rock", "material", 1);
        data.item("void", "nothing", 0);
        data.acquisitionRules("acq_character", 1);
        data.acquisitionRule("acq_character", 1, "rarity:5", 3, Map.of("star", 10L), Map.of("star", 25L));
        data.acquisitionRule("acq_character", 1, "item:star_hero", 3, Map.of("star", 10L), Map.of("star", 40L));
        data.acquisitionRules("acq_material", 1);
        data.acquisitionRule("acq_material", 1, "rarity:1", null, Map.of(), Map.of());
    }

    private ItemAcquired acquire(ItemId item) {
        return runner.inPlayerTransaction(player, tx -> inventory.acquire(tx, item, SourceType.PULL, new SourceRef("pull-x")));
    }

    private long stars() {
        return runner.inTransaction(dsl -> wallet.balances(dsl, player, Duration.ZERO)).stream()
                .filter(b -> b.currency().equals(STAR)).mapToLong(b -> b.amount().value()).sum();
    }

    private int copies(ItemId item) {
        return runner.inTransaction(dsl -> inventory.copies(dsl, player, item));
    }

    private List<OwnedItem> items() {
        return runner.inTransaction(dsl -> inventory.items(dsl, player));
    }

    private static DomainError error(Runnable action) {
        return assertThatExceptionOfType(DomainException.class).isThrownBy(action::run).actual().error();
    }

    @Test
    void newDuplicateAndMaxedWithinOneTransaction() {
        // a ten-pull with five copies of the same hero: each acquire sees the ones before it
        List<ItemAcquired> results = runner.inPlayerTransaction(player, tx -> {
            List<ItemAcquired> all = new ArrayList<>();
            for (int pull = 1; pull <= 5; pull++) {
                all.add(inventory.acquire(tx, HERO, SourceType.PULL, new SourceRef("pull-" + pull)));
            }
            return all;
        });

        assertThat(results).extracting(ItemAcquired::outcome).containsExactly(
                AcquisitionOutcome.NEW, AcquisitionOutcome.DUPLICATE, AcquisitionOutcome.DUPLICATE,
                AcquisitionOutcome.MAXED_CONVERTED, AcquisitionOutcome.MAXED_CONVERTED);
        assertThat(results).extracting(ItemAcquired::copiesBefore).containsExactly(0, 1, 2, 3, 3);
        assertThat(results).extracting(ItemAcquired::copiesAfter).containsExactly(1, 2, 3, 3, 3);
        assertThat(results.get(0).grants()).isEmpty();
        assertThat(results.get(1).grants()).singleElement()
                .satisfies(grant -> assertThat(grant.granted().value()).isEqualTo(10));
        assertThat(results.get(3).grants()).singleElement()
                .satisfies(grant -> assertThat(grant.granted().value()).isEqualTo(25));
        assertThat(results).extracting(ItemAcquired::rulesId, ItemAcquired::rulesVersion)
                .containsOnly(org.assertj.core.groups.Tuple.tuple("acq_character", 1));
        assertThat(stars()).isEqualTo(10 + 10 + 25 + 25);
        assertThat(copies(HERO)).isEqualTo(3);

        // every currency entry points back to its acquisition, which points to the pull
        List<String> refs = runner.inTransaction(dsl -> dsl.select(LEDGER.SOURCE_REF).from(LEDGER)
                .where(LEDGER.SOURCE_TYPE.eq("ACQUISITION"), LEDGER.REASON.eq(LedgerReason.GRANT.name()))
                .orderBy(LEDGER.ENTRY_ID).fetch(LEDGER.SOURCE_REF));
        assertThat(refs).containsExactly(
                "acquisition:" + results.get(1).acquisitionId(), "acquisition:" + results.get(2).acquisitionId(),
                "acquisition:" + results.get(3).acquisitionId(), "acquisition:" + results.get(4).acquisitionId());
        List<String> sources = runner.inTransaction(dsl -> dsl.select(ACQUISITION.SOURCE_REF).from(ACQUISITION)
                .orderBy(ACQUISITION.ACQUISITION_ID).fetch(ACQUISITION.SOURCE_REF));
        assertThat(sources).containsExactly("pull-1", "pull-2", "pull-3", "pull-4", "pull-5");
    }

    @Test
    void itemOverridesWinAndUnlimitedRulesKeepCounting() {
        for (int i = 0; i < 4; i++) {
            acquire(STAR_HERO);
        }
        assertThat(stars()).isEqualTo(10 + 10 + 40);

        for (int i = 0; i < 12; i++) {
            acquire(ROCK);
        }
        ItemAcquired rock = acquire(ROCK);
        assertThat(rock.outcome()).isEqualTo(AcquisitionOutcome.DUPLICATE);
        assertThat(rock.copiesAfter()).isEqualTo(13);
        assertThat(rock.grants()).isEmpty();
    }

    @Test
    void theNewestRulesVersionIsInForce() {
        acquire(HERO);
        data.acquisitionRules("acq_character", 2);
        data.acquisitionRule("acq_character", 2, "rarity:5", 1, Map.of(), Map.of("star", 7L));

        ItemAcquired second = acquire(HERO);

        assertThat(second.rulesVersion()).isEqualTo(2);
        assertThat(second.outcome()).isEqualTo(AcquisitionOutcome.MAXED_CONVERTED);
        assertThat(second.copiesAfter()).isEqualTo(1);
        assertThat(stars()).isEqualTo(7);
    }

    @Test
    void itemsWithoutRulesCannotBeAcquired() {
        assertThat(error(() -> acquire(new ItemId("ghost")))).isEqualTo(new DomainError.NotFound("item", "ghost"));
        assertThat(error(() -> acquire(new ItemId("void"))))
                .isEqualTo(new DomainError.Conflict("Item void is in a category without acquisition rules"));
        assertThat(error(() -> acquire(SWORD)))
                .isEqualTo(new DomainError.Conflict("Acquisition rules acq_character v1 have no rule for sword"));
        data.category("relic", "acq_relic");
        data.item("relic_a", "relic", 1);
        assertThat(error(() -> acquire(new ItemId("relic_a"))))
                .isEqualTo(new DomainError.Conflict("Acquisition rules acq_relic have not been imported"));
        assertThat(items()).isEmpty();
    }

    @Test
    void theInventoryListsOwnedItems() {
        acquire(ROCK);
        acquire(HERO);
        acquire(HERO);
        acquire(STAR_HERO);

        assertThat(items())
                .extracting(OwnedItem::item, OwnedItem::copies)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(HERO, 2),
                        org.assertj.core.groups.Tuple.tuple(STAR_HERO, 1),
                        org.assertj.core.groups.Tuple.tuple(ROCK, 1));
    }

    @Test
    void theAcquisitionLogIsAppendOnly() {
        acquire(HERO);

        assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> runner.inTransaction(dsl ->
                dsl.update(ACQUISITION).set(ACQUISITION.OUTCOME, "DUPLICATE").execute()));
    }
}
