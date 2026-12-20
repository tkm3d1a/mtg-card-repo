package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.time.LocalDate;

/**
 * What a sync run did.
 *
 * @param buildDate               tcgcsv build date the prices are recorded under (null when
 *                                no request was made)
 * @param requests                HTTP requests sent to tcgcsv
 * @param snapshotsWritten        card price_snapshot rows inserted or updated
 * @param sealedSnapshotsWritten  sealed_price_snapshot rows inserted or updated
 * @param sealedProductsUpserted  sealed catalog rows inserted or updated
 * @param unmatched               owned cards or sealed items with a TCGplayer product that
 *                                got no market price
 */
public record TcgcsvSyncResult(Status status, LocalDate buildDate, int requests, int snapshotsWritten,
        int sealedSnapshotsWritten, int sealedProductsUpserted, int unmatched) {

    static TcgcsvSyncResult of(Status status) {
        return new TcgcsvSyncResult(status, null, 0, 0, 0, 0, 0);
    }

    public enum Status {
        /** The build was synced: catalog refreshed and prices written for owned items. */
        SYNCED,
        /** This build was already synced; nothing fetched beyond last-updated.txt. */
        ALREADY_SYNCED,
        /** Sealed catalog sync is off and nothing owned has a TCGplayer id; tcgcsv was not contacted. */
        NOTHING_OWNED,
        /** Another sync was in progress. */
        BUSY
    }
}
