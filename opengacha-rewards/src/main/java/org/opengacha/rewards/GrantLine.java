package org.opengacha.rewards;

import java.util.List;
import java.util.Objects;
import org.opengacha.common.id.CurrencyId;
import org.opengacha.common.id.ItemId;
import org.opengacha.config.RewardLineDef;

/** One thing a grant gives: an amount of a currency, or copies of an item. */
public sealed interface GrantLine {

    /** The most copies of one item a single line may give. */
    int MAX_COPIES = 1_000;

    record Currency(CurrencyId currency, long amount) implements GrantLine {
        public Currency {
            Objects.requireNonNull(currency, "currency");
            if (amount <= 0) {
                throw new IllegalArgumentException("A currency line must be positive");
            }
        }
    }

    record Item(ItemId item, int copies) implements GrantLine {
        public Item {
            Objects.requireNonNull(item, "item");
            if (copies <= 0 || copies > MAX_COPIES) {
                throw new IllegalArgumentException("An item line gives 1 to " + MAX_COPIES + " copies");
            }
        }
    }

    static List<GrantLine> of(List<RewardLineDef> lines) {
        return lines.stream().<GrantLine>map(line -> line.currency() != null
                ? new Currency(line.currency(), line.amount())
                : new Item(Objects.requireNonNull(line.item()), Math.toIntExact(line.amount()))).toList();
    }

    /** The form campaigns, mail and drops store. */
    static List<RewardLineDef> definitions(List<GrantLine> lines) {
        return lines.stream().map(line -> switch (line) {
            case Currency c -> new RewardLineDef(c.currency(), null, c.amount());
            case Item i -> new RewardLineDef(null, i.item(), i.copies());
        }).toList();
    }

    /** Lines as JSON text, the way the database holds them. */
    static String write(List<GrantLine> lines) {
        return Db.write(lines);
    }

    /** Lines written by {@link #write}. */
    static List<GrantLine> read(String json) {
        return Db.read(json);
    }

    static GrantLine currency(String currency, long amount) {
        return new Currency(new CurrencyId(currency), amount);
    }

    static GrantLine item(String item, int copies) {
        return new Item(new ItemId(item), copies);
    }

    /** How much of the subject this line gives, or 0 if the subject does not match it. */
    default long quantityOf(String subject) {
        return switch (this) {
            case Currency c -> subject.equals(c.currency().value()) ? c.amount() : 0;
            case Item i -> matchesItem(subject, i.item().value()) ? i.copies() : 0;
        };
    }

    private static boolean matchesItem(String subject, String item) {
        if (!subject.startsWith("item:")) {
            return false;
        }
        String pattern = subject.substring(5);
        return pattern.endsWith("*") ? item.startsWith(pattern.substring(0, pattern.length() - 1)) : item.equals(pattern);
    }
}
