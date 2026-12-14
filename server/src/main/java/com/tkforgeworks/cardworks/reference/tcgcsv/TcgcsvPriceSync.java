package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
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
 * Daily TCGplayer price sync from tcgcsv into {@code price_snapshot}.
 *
 * <p>Steps: load the owned (printing, finish) pairs that have a TCGplayer product id (stop
 * here, without contacting tcgcsv, if there are none) → read {@code last-updated.txt} and stop
 * if that build already has a SUCCESS row in {@code bulk_refresh_log} → fetch the category's
 * groups and each group's prices → upsert one {@code TCGPLAYER}/USD row per matched pair,
 * dated with the build's UTC date, in one transaction with the log row's SUCCESS update.
 *
 * <p>A failure marks the log row FAILED and writes no snapshots, so the next run retries
 * the build. Upserts make a forced re-run of the same build safe.
 */
@Service
public class TcgcsvPriceSync {

    static final String BULK_TYPE = "tcgcsv_prices";
    static final String CURRENCY = "USD";

    private static final Logger log = LoggerFactory.getLogger(TcgcsvPriceSync.class);

    private final TcgcsvClient client;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final int categoryId;
    private final AtomicBoolean running = new AtomicBoolean();

    public TcgcsvPriceSync(TcgcsvClient client, JdbcTemplate jdbc, TransactionTemplate tx,
            CardworksProperties properties) {
        this.client = client;
        this.jdbc = jdbc;
        this.tx = tx;
        this.categoryId = properties.tcgcsv().categoryId();
    }

    /** Syncs the latest tcgcsv build unless it was already synced. */
    public TcgcsvSyncResult syncLatest() {
        return sync(false);
    }

    /**
     * @param force re-fetch and upsert even when the latest build already has a SUCCESS row
     *              (e.g. after copies were added since the last run)
     */
    public TcgcsvSyncResult sync(boolean force) {
        if (!running.compareAndSet(false, true)) {
            return new TcgcsvSyncResult(TcgcsvSyncResult.Status.BUSY, null, 0, 0, 0);
        }
        try {
            return doSync(force);
        } finally {
            running.set(false);
        }
    }

    private TcgcsvSyncResult doSync(boolean force) {
        List<PriceTarget> targets = ownedTargets();
        if (targets.isEmpty()) {
            log.info("tcgcsv sync: no active copies with a TCGplayer product id, nothing to fetch");
            return new TcgcsvSyncResult(TcgcsvSyncResult.Status.NOTHING_OWNED, null, 0, 0, 0);
        }

        int requestsBefore = client.requestCount();
        Instant built = client.lastUpdated();
        LocalDate buildDate = built.atZone(ZoneOffset.UTC).toLocalDate();
        if (!force && alreadySynced(buildDate)) {
            log.info("tcgcsv sync: build {} already synced", built);
            return new TcgcsvSyncResult(TcgcsvSyncResult.Status.ALREADY_SYNCED, buildDate,
                    client.requestCount() - requestsBefore, 0, 0);
        }

        long logId = startLog(buildDate);
        try {
            TcgcsvPriceMatcher matcher = new TcgcsvPriceMatcher(targets);
            for (TcgcsvGroup group : client.groups(categoryId)) {
                matcher.accept(client.prices(categoryId, group.groupId()));
            }
            List<PriceSnapshotRow> rows = matcher.snapshots();
            tx.executeWithoutResult(status -> {
                upsert(rows, buildDate);
                finishLog(logId, RefreshStatus.SUCCESS, rows.size(), null);
            });
            int requests = client.requestCount() - requestsBefore;
            log.info("tcgcsv sync: build {} wrote {} snapshots for {} owned pairs ({} without a market price, {} requests)",
                    built, rows.size(), targets.size(), matcher.unmatchedCount(), requests);
            return new TcgcsvSyncResult(TcgcsvSyncResult.Status.SYNCED, buildDate, requests, rows.size(),
                    matcher.unmatchedCount());
        } catch (RuntimeException e) {
            finishLog(logId, RefreshStatus.FAILED, null, e.toString());
            throw e;
        }
    }

    private List<PriceTarget> ownedTargets() {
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

    private void finishLog(long id, RefreshStatus status, Integer snapshots, String error) {
        jdbc.update("""
                UPDATE bulk_refresh_log
                SET status = ?, completed_at = now(), snapshots_written = ?, error_detail = ?
                WHERE id = ?
                """, status.name(), snapshots, error, id);
    }

    private void upsert(List<PriceSnapshotRow> rows, LocalDate buildDate) {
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
}
