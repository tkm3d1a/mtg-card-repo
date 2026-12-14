package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.time.LocalDate;

/**
 * What a sync run did.
 *
 * @param buildDate         tcgcsv build date the prices are recorded under (null when no
 *                          request was made)
 * @param requests          HTTP requests sent to tcgcsv
 * @param snapshotsWritten  price_snapshot rows inserted or updated
 * @param unmatched         owned pairs with a TCGplayer product that got no market price
 */
public record TcgcsvSyncResult(Status status, LocalDate buildDate, int requests, int snapshotsWritten, int unmatched) {

    public enum Status {
        /** Prices for the build were written. */
        SYNCED,
        /** This build was already synced; nothing fetched beyond last-updated.txt. */
        ALREADY_SYNCED,
        /** No active copy has a TCGplayer product id; tcgcsv was not contacted. */
        NOTHING_OWNED,
        /** Another sync was in progress. */
        BUSY
    }
}
