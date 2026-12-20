package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.tkforgeworks.cardworks.common.Finish;
import com.tkforgeworks.cardworks.common.PriceSource;
import com.tkforgeworks.cardworks.common.config.CardworksProperties;
import com.tkforgeworks.cardworks.reference.RefreshStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Daily TCGplayer sync from tcgcsv: the sealed catalog, then prices for owned cards
 * ({@code price_snapshot}) and owned sealed product ({@code sealed_price_snapshot}).
 *
 * <p>Steps: read {@code last-updated.txt} and stop if that build already has a SUCCESS row in
 * {@code bulk_refresh_log} → fetch the category's groups and refresh the sealed catalog for
 * groups TCGplayer changed → load owned cards and sealed items that have a TCGplayer product
 * → fetch prices (every group when cards are owned, since Scryfall gives no group; otherwise
 * only the groups of owned sealed items) → upsert one {@code TCGPLAYER}/USD row per owned
 * item, dated with the build's UTC date, in one transaction with the log row's SUCCESS
 * update.
 *
 * <p>With the sealed catalog turned off and nothing owned, tcgcsv is not contacted at all.
 * A failure marks the log row FAILED and writes no snapshots, so the next run retries the
 * build. Upserts make a forced re-run of the same build safe.
 */
@Service
public class TcgcsvPriceSync {

    static final String BULK_TYPE = "tcgcsv_prices";
    static final String CURRENCY = "USD";

    private static final Logger log = LoggerFactory.getLogger(TcgcsvPriceSync.class);

    private final TcgcsvClient client;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final SealedCatalogSync catalog;
    private final int categoryId;
    private final boolean sealedCatalog;
    private final AtomicBoolean running = new AtomicBoolean();

    public TcgcsvPriceSync(TcgcsvClient client, JdbcTemplate jdbc, TransactionTemplate tx,
            SealedCatalogSync catalog, CardworksProperties properties) {
        this.client = client;
        this.jdbc = jdbc;
        this.tx = tx;
        this.catalog = catalog;
        this.categoryId = properties.tcgcsv().categoryId();
        this.sealedCatalog = properties.tcgcsv().sealedCatalog();
    }

    /** Syncs the latest tcgcsv build unless it was already synced. */
    public TcgcsvSyncResult syncLatest() {
        return sync(false);
    }

    /**
     * @param force re-fetch and upsert even when the latest build already has a SUCCESS row
     *              (e.g. after items were added since the last run)
     */
    public TcgcsvSyncResult sync(boolean force) {
        if (!running.compareAndSet(false, true)) {
            return TcgcsvSyncResult.of(TcgcsvSyncResult.Status.BUSY);
        }
        try {
            return doSync(force);
        } finally {
            running.set(false);
        }
    }

    private TcgcsvSyncResult doSync(boolean force) {
        if (!sealedCatalog && ownedCards().isEmpty() && ownedSealed().isEmpty()) {
            log.info("tcgcsv sync: sealed catalog off and nothing owned has a TCGplayer id, nothing to fetch");
            return TcgcsvSyncResult.of(TcgcsvSyncResult.Status.NOTHING_OWNED);
        }

        int requestsBefore = client.requestCount();
        Instant built = client.lastUpdated();
        LocalDate buildDate = built.atZone(ZoneOffset.UTC).toLocalDate();
        if (!force && alreadySynced(buildDate)) {
            log.info("tcgcsv sync: build {} already synced", built);
            return new TcgcsvSyncResult(TcgcsvSyncResult.Status.ALREADY_SYNCED, buildDate,
                    client.requestCount() - requestsBefore, 0, 0, 0, 0);
        }

        long logId = startLog(buildDate);
        try {
            List<TcgcsvGroup> groups = client.groups(categoryId);
            int sealedUpserted = 0;
            if (sealedCatalog) {
                catalog.upsertGroups(categoryId, groups);
                sealedUpserted = catalog.refreshChangedGroups(categoryId, groups);
            }

            List<PriceTarget> cards = ownedCards();
            List<OwnedSealed> sealed = ownedSealed();
            TcgcsvPriceMatcher cardMatcher = new TcgcsvPriceMatcher(cards);
            Map<Integer, UUID> sealedWanted = new HashMap<>();
            Set<Integer> sealedGroups = new HashSet<>();
            sealed.forEach(s -> {
                sealedWanted.put(s.tcgplayerProductId(), s.id());
                sealedGroups.add(s.groupId());
            });
            SealedPriceMatcher sealedMatcher = new SealedPriceMatcher(sealedWanted);

            boolean anyCards = !cardMatcher.wantedProductIds().isEmpty();
            for (TcgcsvGroup group : groups) {
                if (anyCards || sealedGroups.contains(group.groupId())) {
                    List<TcgcsvPrice> prices = client.prices(categoryId, group.groupId());
                    cardMatcher.accept(prices);
                    sealedMatcher.accept(prices);
                }
            }

            List<PriceSnapshotRow> cardRows = cardMatcher.snapshots();
            List<SealedPriceMatcher.Row> sealedRows = sealedMatcher.snapshots();
            int catalogRows = sealedUpserted;
            tx.executeWithoutResult(status -> {
                upsertCards(cardRows, buildDate);
                upsertSealed(sealedRows, buildDate);
                finishLog(logId, RefreshStatus.SUCCESS, cardRows.size() + sealedRows.size(), catalogRows, null);
            });
            int requests = client.requestCount() - requestsBefore;
            int unmatched = cardMatcher.unmatchedCount() + sealedMatcher.unmatchedCount();
            log.info("tcgcsv sync: build {} wrote {} card and {} sealed snapshots, {} sealed catalog rows "
                    + "({} owned items without a market price, {} requests)",
                    built, cardRows.size(), sealedRows.size(), sealedUpserted, unmatched, requests);
            return new TcgcsvSyncResult(TcgcsvSyncResult.Status.SYNCED, buildDate, requests, cardRows.size(),
                    sealedRows.size(), sealedUpserted, unmatched);
        } catch (RuntimeException e) {
            finishLog(logId, RefreshStatus.FAILED, null, null, e.toString());
            throw e;
        }
    }

    /** An active sealed copy's product, with its TCGplayer ids. */
    private record OwnedSealed(UUID id, int tcgplayerProductId, int groupId) {
    }

    private List<PriceTarget> ownedCards() {
        return jdbc.query("""
                SELECT DISTINCT p.id, c.finish, p.tcgplayer_id, p.tcgplayer_etched_id
                FROM card_copy c
                JOIN card_printing p ON p.id = c.printing_id
                WHERE c.removed_at IS NULL
                  AND (p.tcgplayer_id IS NOT NULL OR p.tcgplayer_etched_id IS NOT NULL)
                """,
                (rs, i) -> new PriceTarget(
                        rs.getObject("id", UUID.class),
                        Finish.valueOf(rs.getString("finish")),
                        rs.getObject("tcgplayer_id", Integer.class),
                        rs.getObject("tcgplayer_etched_id", Integer.class)));
    }

    private List<OwnedSealed> ownedSealed() {
        return jdbc.query("""
                SELECT DISTINCT s.id, s.tcgplayer_product_id, s.group_id
                FROM sealed_copy c
                JOIN sealed_product s ON s.id = c.sealed_product_id
                WHERE c.removed_at IS NULL
                """,
                (rs, i) -> new OwnedSealed(
                        rs.getObject("id", UUID.class), rs.getInt("tcgplayer_product_id"), rs.getInt("group_id")));
    }

    private boolean alreadySynced(LocalDate buildDate) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM bulk_refresh_log
                WHERE bulk_type = ? AND source_file_date = ? AND status = ?
                """, Integer.class, BULK_TYPE, Date.valueOf(buildDate), RefreshStatus.SUCCESS.name());
        return count != null && count > 0;
    }

    private long startLog(LocalDate buildDate) {
        Long id = jdbc.queryForObject("""
                INSERT INTO bulk_refresh_log (bulk_type, source_file_date, status)
                VALUES (?, ?, ?) RETURNING id
                """, Long.class, BULK_TYPE, Date.valueOf(buildDate), RefreshStatus.RUNNING.name());
        return Objects.requireNonNull(id);
    }

    private void finishLog(long id, RefreshStatus status, Integer snapshots, Integer sealedUpserted, String error) {
        jdbc.update("""
                UPDATE bulk_refresh_log
                SET status = ?, completed_at = now(), snapshots_written = ?, sealed_upserted = ?, error_detail = ?
                WHERE id = ?
                """, status.name(), snapshots, sealedUpserted, error, id);
    }

    private void upsertCards(List<PriceSnapshotRow> rows, LocalDate buildDate) {
        Date captured = Date.valueOf(buildDate);
        jdbc.batchUpdate("""
                INSERT INTO price_snapshot (printing_id, finish, source, currency, captured_date, amount)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (printing_id, finish, source, currency, captured_date)
                DO UPDATE SET amount = EXCLUDED.amount
                """, rows, 500, (ps, row) -> {
                    ps.setObject(1, row.printingId());
                    ps.setString(2, row.finish().name());
                    ps.setString(3, PriceSource.TCGPLAYER.name());
                    ps.setString(4, CURRENCY);
                    ps.setDate(5, captured);
                    ps.setBigDecimal(6, row.amount());
                });
    }

    private void upsertSealed(List<SealedPriceMatcher.Row> rows, LocalDate buildDate) {
        Date captured = Date.valueOf(buildDate);
        jdbc.batchUpdate("""
                INSERT INTO sealed_price_snapshot (sealed_product_id, source, currency, captured_date, amount)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (sealed_product_id, source, currency, captured_date)
                DO UPDATE SET amount = EXCLUDED.amount
                """, rows, 500, (ps, row) -> {
                    ps.setObject(1, row.sealedProductId());
                    ps.setString(2, PriceSource.TCGPLAYER.name());
                    ps.setString(3, CURRENCY);
                    ps.setDate(4, captured);
                    ps.setBigDecimal(5, row.amount());
                });
    }
}
