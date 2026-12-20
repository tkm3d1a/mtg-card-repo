package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Picks one market price per owned sealed product. Pure, like {@link TcgcsvPriceMatcher}.
 * Sealed products normally list only the {@code Normal} subtype; when there are several,
 * {@code Normal} wins. No market price means no row.
 */
final class SealedPriceMatcher {

    /** One {@code sealed_price_snapshot} row to write: USD, rounded to cents. */
    record Row(UUID sealedProductId, BigDecimal amount) {
    }

    private final Map<Integer, UUID> wanted;
    private final Map<Integer, BigDecimal> normal = new HashMap<>();
    private final Map<Integer, BigDecimal> other = new HashMap<>();

    /** @param wanted owned sealed products, TCGplayer product id to sealed_product id */
    SealedPriceMatcher(Map<Integer, UUID> wanted) {
        this.wanted = wanted;
    }

    void accept(List<TcgcsvPrice> prices) {
        for (TcgcsvPrice price : prices) {
            if (!wanted.containsKey(price.productId()) || price.marketPrice() == null) {
                continue;
            }
            if (TcgcsvPriceMatcher.NORMAL.equalsIgnoreCase(price.subTypeName())) {
                normal.put(price.productId(), price.marketPrice());
            } else {
                other.putIfAbsent(price.productId(), price.marketPrice());
            }
        }
    }

    List<Row> snapshots() {
        List<Row> rows = new ArrayList<>();
        wanted.forEach((productId, sealedId) -> {
            BigDecimal amount = normal.getOrDefault(productId, other.get(productId));
            if (amount != null) {
                rows.add(new Row(sealedId, amount.setScale(2, RoundingMode.HALF_UP)));
            }
        });
        return rows;
    }

    int unmatchedCount() {
        return wanted.size() - snapshots().size();
    }
}
