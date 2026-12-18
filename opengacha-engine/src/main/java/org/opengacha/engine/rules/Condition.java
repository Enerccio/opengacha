package org.opengacha.engine.rules;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.opengacha.common.id.CategoryId;
import org.opengacha.common.id.FundingSource;
import org.opengacha.common.id.ItemId;
import org.opengacha.common.id.Tag;
import org.opengacha.engine.PityTrigger;
import org.opengacha.engine.event.Funding;
import org.opengacha.engine.event.PullEvent;

/** When a rule fires. A closed set: there is no scripting. Conditions read only the event and the catalog. */
public sealed interface Condition {

    boolean test(PullEvent event, ItemCatalog catalog);

    /** A condition that always holds: an empty {@link All}. */
    static Condition always() {
        return new All(List.of());
    }

    /** The banner has this tag. */
    record BannerTag(Tag tag) implements Condition {
        public BannerTag {
            Objects.requireNonNull(tag, "tag");
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return event.banner().tags().contains(tag);
        }
    }

    /** The rolled item is in this category. */
    record Category(CategoryId category) implements Condition {
        public Category {
            Objects.requireNonNull(category, "category");
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return event.result().category().equals(category);
        }
    }

    /** The rolled rarity is between {@code min} and {@code max}, inclusive. */
    record Rarity(int min, int max) implements Condition {
        public Rarity {
            if (min < 0 || max < min) {
                throw new IllegalArgumentException("Invalid rarity range: " + min + ".." + max);
            }
        }

        public static Rarity exactly(int rarity) {
            return new Rarity(rarity, rarity);
        }

        public static Rarity atLeast(int rarity) {
            return new Rarity(rarity, Integer.MAX_VALUE);
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            int rarity = event.result().rarity();
            return rarity >= min && rarity <= max;
        }
    }

    /** The rolled item is this item. */
    record Item(ItemId item) implements Condition {
        public Item {
            Objects.requireNonNull(item, "item");
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return event.result().item().equals(item);
        }
    }

    /** The rolled item has this catalog tag. */
    record ItemTag(Tag tag) implements Condition {
        public ItemTag {
            Objects.requireNonNull(tag, "tag");
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return catalog.tags(event.result().item()).contains(tag);
        }
    }

    /** The rolled item is featured. */
    record Featured() implements Condition {
        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return event.result().featured();
        }
    }

    /** Pity raised the rate of the tier that was hit in one of these ways. */
    record PityTriggered(Set<PityTrigger> triggers) implements Condition {
        public PityTriggered {
            triggers = Set.copyOf(triggers);
            if (triggers.isEmpty()) {
                throw new IllegalArgumentException("Pity condition needs at least one trigger");
            }
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return triggers.contains(event.result().pityTriggered());
        }
    }

    /** A guarantee forced part of the roll. */
    record GuaranteeUsed() implements Condition {
        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return event.result().guaranteeUsed();
        }
    }

    /**
     * Where the cost came from. {@code ANY_OF}: some of it came from these sources. {@code ALL_OF}:
     * all of it did. A pull with no cost matches neither.
     */
    record FundedBy(Set<FundingSource> sources, Match match) implements Condition {
        public enum Match {
            ANY_OF,
            ALL_OF
        }

        public FundedBy {
            sources = Set.copyOf(sources);
            Objects.requireNonNull(match, "match");
            if (sources.isEmpty()) {
                throw new IllegalArgumentException("Funding condition needs at least one source");
            }
        }

        public static FundedBy anyOf(String... sources) {
            return new FundedBy(Arrays.stream(sources).map(FundingSource::new).collect(java.util.stream.Collectors.toSet()), Match.ANY_OF);
        }

        public static FundedBy allOf(String... sources) {
            return new FundedBy(Arrays.stream(sources).map(FundingSource::new).collect(java.util.stream.Collectors.toSet()), Match.ALL_OF);
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            List<Funding> funding = event.fundedBy();
            if (funding.isEmpty()) {
                return false;
            }
            return match == Match.ANY_OF
                    ? funding.stream().anyMatch(part -> sources.contains(part.source()))
                    : funding.stream().allMatch(part -> sources.contains(part.source()));
        }
    }

    /** All of the conditions hold. Empty means always. */
    record All(List<Condition> conditions) implements Condition {
        public All {
            conditions = List.copyOf(conditions);
        }

        public static All of(Condition... conditions) {
            return new All(List.of(conditions));
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return conditions.stream().allMatch(condition -> condition.test(event, catalog));
        }
    }

    /** At least one of the conditions holds. */
    record Any(List<Condition> conditions) implements Condition {
        public Any {
            conditions = List.copyOf(conditions);
            if (conditions.isEmpty()) {
                throw new IllegalArgumentException("'any' needs at least one condition");
            }
        }

        public static Any of(Condition... conditions) {
            return new Any(List.of(conditions));
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return conditions.stream().anyMatch(condition -> condition.test(event, catalog));
        }
    }

    /** The condition does not hold. */
    record Not(Condition condition) implements Condition {
        public Not {
            Objects.requireNonNull(condition, "condition");
        }

        @Override
        public boolean test(PullEvent event, ItemCatalog catalog) {
            return !condition.test(event, catalog);
        }
    }
}
