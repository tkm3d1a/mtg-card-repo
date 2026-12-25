package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.util.UUID;

import com.tkforgeworks.cardworks.common.Finish;

/**
 * An owned (printing, finish) pair that wants a TCGplayer price, with the printing's
 * TCGplayer product ids (either may be null).
 */
public record PriceTarget(UUID printingId, Finish finish, Integer tcgplayerId, Integer tcgplayerEtchedId) {

    /**
     * The TCGplayer product that carries this finish's price, or null when there is none.
     * Etched copies need the separate etched product: falling back to {@code tcgplayerId}
     * would record the foil price as the etched price.
     */
    Integer productId() {
        return finish == Finish.ETCHED ? tcgplayerEtchedId : tcgplayerId;
    }
}
