/**
 * Reference module: the local Scryfall mirror ({@code card_set}, {@code card_printing},
 * {@code card_face}, {@code price_snapshot}, {@code bulk_refresh_log}).
 *
 * <p>Seeded from the Scryfall bulk file and refreshed nightly. Refresh is upsert-only —
 * never truncate or delete reference rows; collection data holds foreign keys into
 * {@code card_printing}.
 */
package com.tkforgeworks.cardworks.reference;
