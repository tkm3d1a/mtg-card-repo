package com.tkforgeworks.cardworks.reference.tcgcsv;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class SealedPriceMatcherTest {

    static final UUID BOX = UUID.fromString("00000000-0000-0000-0000-00000000b0c5");
    static final UUID BUNDLE = UUID.fromString("00000000-0000-0000-0000-00000000b0d1");

    static TcgcsvPrice price(int productId, String subType, String market) {
        return new TcgcsvPrice(productId, subType, null, null, null,
                market == null ? null : new BigDecimal(market), null);
    }

    @Test
    void takesTheNormalMarketPriceForOwnedProductsOnly() {
        var matcher = new SealedPriceMatcher(Map.of(281270, BOX));

        matcher.accept(List.of(price(281270, "Normal", "206.149"), price(999, "Normal", "10.00")));

        assertThat(matcher.snapshots()).containsExactly(new SealedPriceMatcher.Row(BOX, new BigDecimal("206.15")));
    }

    @Test
    void prefersNormalButFallsBackToAnotherSubtype() {
        var matcher = new SealedPriceMatcher(Map.of(1, BOX, 2, BUNDLE));

        matcher.accept(List.of(price(1, "Foil", "9.00"), price(1, "Normal", "7.00"), price(2, "Foil", "40.00")));

        assertThat(matcher.snapshots()).containsExactlyInAnyOrder(
                new SealedPriceMatcher.Row(BOX, new BigDecimal("7.00")),
                new SealedPriceMatcher.Row(BUNDLE, new BigDecimal("40.00")));
    }

    @Test
    void noMarketPriceMeansNoRow() {
        var matcher = new SealedPriceMatcher(Map.of(1, BOX));

        matcher.accept(List.of(price(1, "Normal", null)));

        assertThat(matcher.snapshots()).isEmpty();
        assertThat(matcher.unmatchedCount()).isEqualTo(1);
    }
}
