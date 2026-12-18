package org.opengacha.wallet;

import java.util.ArrayList;
import java.util.List;
import org.opengacha.common.id.TxnId;
import org.opengacha.common.value.Amount;

/**
 * What a spend did.
 *
 * @param draws the lots drawn, in spend order
 * @param funding the same, by funding source, in spend order; consecutive draws from one source
 *     are merged
 */
public record SpendResult(TxnId txn, LedgerEntry entry, List<Draw> draws, List<FundingShare> funding) {

    public SpendResult {
        draws = List.copyOf(draws);
        funding = List.copyOf(funding);
    }

    public Amount paid() {
        return sum(LotKind.PAID);
    }

    public Amount free() {
        return sum(LotKind.FREE);
    }

    private Amount sum(LotKind kind) {
        Amount total = Amount.ZERO;
        for (Draw draw : draws) {
            if (draw.kind() == kind) {
                total = total.plus(draw.amount());
            }
        }
        return total;
    }

    /**
     * Splits the funding into consecutive parts of the given sizes, such as one per pull of a
     * multi-pull: the first part takes the first lots drawn (design §8.2).
     */
    public List<List<FundingShare>> split(List<Amount> parts) {
        long total = parts.stream().mapToLong(Amount::value).sum();
        if (total != entry.delta() * -1) {
            throw new IllegalArgumentException("Parts add up to " + total + ", the spend was " + -entry.delta());
        }
        List<List<FundingShare>> result = new ArrayList<>();
        int index = 0;
        long left = funding.isEmpty() ? 0 : funding.getFirst().amount().value();
        for (Amount part : parts) {
            List<FundingShare> shares = new ArrayList<>();
            long need = part.value();
            while (need > 0) {
                long take = Math.min(need, left);
                FundingShare share = funding.get(index);
                if (!shares.isEmpty() && shares.getLast().source().equals(share.source())) {
                    FundingShare last = shares.removeLast();
                    shares.add(new FundingShare(last.source(), last.amount().plus(new Amount(take))));
                } else {
                    shares.add(new FundingShare(share.source(), new Amount(take)));
                }
                need -= take;
                left -= take;
                if (left == 0 && index + 1 < funding.size()) {
                    index++;
                    left = funding.get(index).amount().value();
                }
            }
            result.add(List.copyOf(shares));
        }
        return result;
    }
}
