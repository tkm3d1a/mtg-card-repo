package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.tkforgeworks.cardworks.common.Finish;

/**
 * Turns tcgcsv price rows into snapshot rows for the owned targets. Pure: no I/O, so the
 * mapping rules are unit-testable on their own.
 *
 * <p>Rules:
 * <ul>
 *   <li>NONFOIL takes the {@code Normal} subtype of {@code tcgplayer_id}; FOIL takes its
 *       {@code Foil} subtype.</li>
 *   <li>ETCHED takes the etched product ({@code tcgplayer_etched_id}), whatever its subtype
 *       is called, preferring {@code Foil} when it lists more than one.</li>
 *   <li>The amount is the market price rounded to cents. No market price means no row
 *       (absence of a row is absence of a price).</li>
 * </ul>
 */
public final class TcgcsvPriceMatcher {

    static final String NORMAL = "Normal";
    static final String FOIL = "Foil";

    private final Map<Integer, List<PriceTarget>> targetsByProduct = new HashMap<>();
    private final Map<PriceTarget, Candidate> best = new LinkedHashMap<>();

    public TcgcsvPriceMatcher(Collection<PriceTarget> targets) {
        for (PriceTarget target : targets) {
            Integer productId = target.productId();
            if (productId != null) {
                targetsByProduct.computeIfAbsent(productId, id -> new ArrayList<>()).add(target);
            }
        }
    }

    /** Product ids this matcher is looking for. */
    public Set<Integer> wantedProductIds() {
        return targetsByProduct.keySet();
    }

    /** Feeds one group's price rows; call once per group. */
    public void accept(List<TcgcsvPrice> prices) {
        for (TcgcsvPrice price : prices) {
            List<PriceTarget> targets = targetsByProduct.get(price.productId());
            if (targets == null || price.marketPrice() == null) {
                continue;
            }
            for (PriceTarget target : targets) {
                int rank = rank(target.finish(), price.subTypeName());
                if (rank < 0) {
                    continue;
                }
                Candidate current = best.get(target);
                if (current == null || rank < current.rank()) {
                    best.put(target, new Candidate(rank, price.marketPrice()));
                }
            }
        }
    }

    /** Snapshot rows for every target that found a price, one per (printing, finish). */
    public List<PriceSnapshotRow> snapshots() {
        Map<String, PriceSnapshotRow> rows = new LinkedHashMap<>();
        best.forEach((target, candidate) -> rows.putIfAbsent(
                target.printingId() + "/" + target.finish(),
                new PriceSnapshotRow(target.printingId(), target.finish(),
                        candidate.amount().setScale(2, RoundingMode.HALF_UP))));
        return List.copyOf(rows.values());
    }

    /** Targets with a product id that got no usable price. */
    public int unmatchedCount() {
        long withProduct = targetsByProduct.values().stream().mapToLong(List::size).sum();
        return (int) (withProduct - best.size());
    }

    /** 0 is the best match; negative means the subtype does not carry this finish. */
    private static int rank(Finish finish, String subType) {
        return switch (finish) {
            case NONFOIL -> NORMAL.equalsIgnoreCase(subType) ? 0 : -1;
            case FOIL -> FOIL.equalsIgnoreCase(subType) ? 0 : -1;
            case ETCHED -> FOIL.equalsIgnoreCase(subType) ? 0 : 1;
        };
    }

    private record Candidate(int rank, BigDecimal amount) {
    }
}
