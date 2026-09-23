/**
 * Collection module: per-user physical copies ({@code card_copy}).
 *
 * <p>One row per physical card, counts are derived with {@code GROUP BY}. Copies are never
 * deleted; removal sets {@code removed_at}.
 */
package com.tkforgeworks.cardworks.collection;
