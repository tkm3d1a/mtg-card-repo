/**
 * Daily TCGplayer prices and the sealed product catalog from <a href="https://tcgcsv.com">tcgcsv.com</a>, a free mirror of
 * the TCGplayer catalog and price API that rebuilds once a day (around 20:00 UTC).
 *
 * <p>Writes {@code price_snapshot} rows with {@code source = TCGPLAYER} (market price, USD)
 * for owned (printing, finish) pairs only, matched through {@code card_printing.tcgplayer_id}
 * and {@code tcgplayer_etched_id}, and {@code sealed_price_snapshot} rows for owned sealed
 * product. Scryfall has no sealed product, so this package also keeps the sealed catalog
 * ({@code tcgplayer_group}, {@code sealed_product}) from tcgcsv's product lists, re-fetching
 * only groups TCGplayer changed. Each run is recorded in {@code bulk_refresh_log} as
 * {@code bulk_type = tcgcsv_prices} with the tcgcsv build date as {@code source_file_date},
 * so a build is synced once.
 *
 * <p>Usage rules from tcgcsv's FAQ that this package follows: check
 * {@code last-updated.txt} before syncing, sync at most once a day, space requests out, send
 * an identifying User-Agent, stay well under 10k requests a day. A Magic sync is one price
 * request per TCGplayer group (set), a few hundred in all, plus product requests for
 * changed groups (all of them on the first run).
 */
package com.tkforgeworks.cardworks.reference.tcgcsv;
