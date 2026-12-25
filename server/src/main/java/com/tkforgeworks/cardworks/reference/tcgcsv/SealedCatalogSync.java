package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import com.tkforgeworks.cardworks.common.text.TextNormalizer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Keeps {@code tcgplayer_group} and the sealed catalog ({@code sealed_product}) in step with
 * tcgcsv. Upsert-only: catalog rows are never deleted, since sealed copies point at them.
 *
 * <p>A group's products are fetched only when its {@code modifiedOn} differs from the value
 * recorded at its last product fetch, so after the first full pass a daily run fetches the
 * handful of groups TCGplayer touched.
 */
@Component
class SealedCatalogSync {

    private final TcgcsvClient client;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    SealedCatalogSync(TcgcsvClient client, JdbcTemplate jdbc, TransactionTemplate tx) {
        this.client = client;
        this.jdbc = jdbc;
        this.tx = tx;
    }

    /** Upserts the groups; links each to card_set when its abbreviation is a set code. */
    void upsertGroups(int categoryId, List<TcgcsvGroup> groups) {
        jdbc.batchUpdate("""
                INSERT INTO tcgplayer_group (group_id, category_id, name, abbreviation, set_code, published_on, modified_on)
                VALUES (?, ?, ?, ?, (SELECT code FROM card_set WHERE code = lower(?)), ?, ?)
                ON CONFLICT (group_id) DO UPDATE SET
                    category_id = EXCLUDED.category_id, name = EXCLUDED.name,
                    abbreviation = EXCLUDED.abbreviation, set_code = EXCLUDED.set_code,
                    published_on = EXCLUDED.published_on, modified_on = EXCLUDED.modified_on
                """, groups, 500, (ps, g) -> {
                    ps.setInt(1, g.groupId());
                    ps.setInt(2, categoryId);
                    ps.setString(3, g.name());
                    ps.setString(4, g.abbreviation());
                    ps.setString(5, g.abbreviation());
                    ps.setDate(6, sqlDate(TcgcsvDates.date(g.publishedOn())));
                    ps.setTimestamp(7, timestamp(TcgcsvDates.instant(g.modifiedOn())));
                });
    }

    /**
     * Fetches products for every group whose catalog is out of date and upserts the sealed
     * ones. Each group commits on its own, so a failure part-way keeps the groups done so far.
     *
     * @return sealed products inserted or updated
     */
    int refreshChangedGroups(int categoryId, List<TcgcsvGroup> groups) {
        int upserted = 0;
        for (TcgcsvGroup group : groups) {
            Instant modified = TcgcsvDates.instant(group.modifiedOn());
            if (!needsProducts(group.groupId(), modified)) {
                continue;
            }
            List<TcgcsvProduct> sealed = client.products(categoryId, group.groupId()).stream()
                    .filter(TcgcsvProduct::isSealed)
                    .toList();
            upserted += Objects.requireNonNull(tx.execute(status -> {
                upsertProducts(group.groupId(), sealed);
                jdbc.update("UPDATE tcgplayer_group SET products_synced_modified_on = ? WHERE group_id = ?",
                        timestamp(modified), group.groupId());
                return sealed.size();
            }));
        }
        return upserted;
    }

    private boolean needsProducts(int groupId, Instant modified) {
        Timestamp synced = jdbc.queryForObject(
                "SELECT products_synced_modified_on FROM tcgplayer_group WHERE group_id = ?",
                Timestamp.class, groupId);
        // Never fetched, or TCGplayer gives no modifiedOn (fetch, rather than miss products).
        return synced == null || modified == null || !synced.toInstant().equals(modified);
    }

    private void upsertProducts(int groupId, List<TcgcsvProduct> products) {
        jdbc.batchUpdate("""
                INSERT INTO sealed_product (tcgplayer_product_id, group_id, name, name_norm, upc, image_url,
                                            tcgplayer_url, released_on, tcgplayer_modified_on)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (tcgplayer_product_id) DO UPDATE SET
                    group_id = EXCLUDED.group_id, name = EXCLUDED.name, name_norm = EXCLUDED.name_norm,
                    upc = EXCLUDED.upc, image_url = EXCLUDED.image_url, tcgplayer_url = EXCLUDED.tcgplayer_url,
                    released_on = EXCLUDED.released_on, tcgplayer_modified_on = EXCLUDED.tcgplayer_modified_on
                """, products, 500, (ps, p) -> {
                    ps.setInt(1, p.productId());
                    ps.setInt(2, groupId);
                    ps.setString(3, p.name());
                    ps.setString(4, TextNormalizer.normalize(p.name()));
                    ps.setString(5, p.upc());
                    ps.setString(6, p.imageUrl());
                    ps.setString(7, p.url());
                    ps.setDate(8, sqlDate(p.presaleInfo() == null ? null : TcgcsvDates.date(p.presaleInfo().releasedOn())));
                    ps.setTimestamp(9, timestamp(TcgcsvDates.instant(p.modifiedOn())));
                });
    }

    private static Date sqlDate(LocalDate date) {
        return date == null ? null : Date.valueOf(date);
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
