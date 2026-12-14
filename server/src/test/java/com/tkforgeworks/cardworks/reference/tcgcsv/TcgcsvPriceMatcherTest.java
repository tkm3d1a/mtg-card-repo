package com.tkforgeworks.cardworks.reference.tcgcsv;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.tkforgeworks.cardworks.common.Finish;
import org.junit.jupiter.api.Test;

class TcgcsvPriceMatcherTest {

    static final UUID SHEOLDRED = UUID.fromString("00000000-0000-0000-0000-000000000107");
    static final UUID CMM_ETCHED = UUID.fromString("00000000-0000-0000-0000-000000000600");

    static TcgcsvPrice price(int productId, String subType, String market) {
        return new TcgcsvPrice(productId, subType, null, null, null,
                market == null ? null : new BigDecimal(market), null);
    }

    @Test
    void mapsNormalToNonfoilAndFoilToFoil() {
        var matcher = new TcgcsvPriceMatcher(List.of(
                new PriceTarget(SHEOLDRED, Finish.NONFOIL, 284032, null),
                new PriceTarget(SHEOLDRED, Finish.FOIL, 284032, null)));

        matcher.accept(List.of(price(284032, "Normal", "71.35"), price(284032, "Foil", "88.10")));

        assertThat(matcher.snapshots()).containsExactlyInAnyOrder(
                new PriceSnapshotRow(SHEOLDRED, Finish.NONFOIL, new BigDecimal("71.35")),
                new PriceSnapshotRow(SHEOLDRED, Finish.FOIL, new BigDecimal("88.10")));
    }

    @Test
    void onlyWritesOwnedFinishes() {
        var matcher = new TcgcsvPriceMatcher(List.of(new PriceTarget(SHEOLDRED, Finish.NONFOIL, 284032, null)));

        matcher.accept(List.of(price(284032, "Normal", "71.35"), price(284032, "Foil", "88.10"),
                price(999, "Normal", "1.00")));

        assertThat(matcher.snapshots()).containsExactly(
                new PriceSnapshotRow(SHEOLDRED, Finish.NONFOIL, new BigDecimal("71.35")));
    }

    @Test
    void etchedUsesTheEtchedProductAndPrefersItsFoilSubtype() {
        var matcher = new TcgcsvPriceMatcher(List.of(new PriceTarget(CMM_ETCHED, Finish.ETCHED, 500, 501)));

        matcher.accept(List.of(price(500, "Foil", "3.00"), price(501, "Normal", "9.00"), price(501, "Foil", "12.50")));

        assertThat(matcher.snapshots()).containsExactly(
                new PriceSnapshotRow(CMM_ETCHED, Finish.ETCHED, new BigDecimal("12.50")));
    }

    @Test
    void etchedWithoutAnEtchedProductGetsNoPrice() {
        var matcher = new TcgcsvPriceMatcher(List.of(new PriceTarget(CMM_ETCHED, Finish.ETCHED, 500, null)));

        matcher.accept(List.of(price(500, "Foil", "3.00")));

        assertThat(matcher.snapshots()).isEmpty();
        assertThat(matcher.wantedProductIds()).isEmpty();
    }

    @Test
    void missingMarketPriceWritesNoRowAndCountsAsUnmatched() {
        var matcher = new TcgcsvPriceMatcher(List.of(
                new PriceTarget(SHEOLDRED, Finish.NONFOIL, 284032, null),
                new PriceTarget(SHEOLDRED, Finish.FOIL, 284032, null)));

        matcher.accept(List.of(price(284032, "Normal", null), price(284032, "Foil", "88.10")));

        assertThat(matcher.snapshots()).containsExactly(
                new PriceSnapshotRow(SHEOLDRED, Finish.FOIL, new BigDecimal("88.10")));
        assertThat(matcher.unmatchedCount()).isEqualTo(1);
    }

    @Test
    void roundsToCents() {
        var matcher = new TcgcsvPriceMatcher(List.of(new PriceTarget(SHEOLDRED, Finish.NONFOIL, 1, null)));

        matcher.accept(List.of(price(1, "Normal", "0.125")));

        assertThat(matcher.snapshots().getFirst().amount()).isEqualByComparingTo("0.13");
    }
}
