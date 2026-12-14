package com.tkforgeworks.cardworks.reference.tcgcsv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * End-to-end sync against real Postgres (Flyway V1 + V2) and an in-process fake tcgcsv.
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class TcgcsvPriceSyncTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"));

    static final FakeTcgcsv TCGCSV = startFake();

    static final String SHEOLDRED = "00000000-0000-0000-0000-000000000107";
    static final String ETCHED_CARD = "00000000-0000-0000-0000-000000000600";
    static final String NO_TCGPLAYER = "00000000-0000-0000-0000-000000000700";
    static final String SOLD_CARD = "00000000-0000-0000-0000-000000000800";
    static final String UNOWNED = "00000000-0000-0000-0000-000000000900";
    static final String USER = "00000000-0000-0000-0000-0000000000a1";

    @DynamicPropertySource
    static void tcgcsv(DynamicPropertyRegistry registry) {
        registry.add("cardworks.tcgcsv.base-url", () -> TCGCSV.baseUrl().toString());
        registry.add("cardworks.tcgcsv.request-spacing", () -> "0ms");
        registry.add("cardworks.tcgcsv.enabled", () -> "false");
    }

    @Autowired
    TcgcsvPriceSync sync;

    @Autowired
    JdbcTemplate jdbc;

    @AfterAll
    static void stopFake() {
        TCGCSV.close();
    }

    @BeforeEach
    void seed() {
        jdbc.execute("TRUNCATE price_snapshot, bulk_refresh_log, card_copy, ingest_event, scan_session, "
                + "collection_valuation, app_user, card_face, card_printing, card_set CASCADE");
        jdbc.update("INSERT INTO card_set (code, name, set_type) VALUES ('dmu', 'Dominaria United', 'expansion'),"
                + " ('cmm', 'Commander Masters', 'masters')");
        printing(SHEOLDRED, "dmu", "107", "nonfoil,foil", 284032, null);
        printing(ETCHED_CARD, "cmm", "600", "nonfoil,foil,etched", 500, 501);
        printing(NO_TCGPLAYER, "dmu", "700", "nonfoil", null, null);
        printing(SOLD_CARD, "dmu", "800", "nonfoil", 888, null);
        printing(UNOWNED, "dmu", "900", "nonfoil", 777, null);
        jdbc.update("INSERT INTO app_user (id, username) VALUES (?::uuid, 'tim')", USER);
        copy(SHEOLDRED, "NONFOIL", false);
        copy(SHEOLDRED, "NONFOIL", false);
        copy(SHEOLDRED, "FOIL", false);
        copy(ETCHED_CARD, "ETCHED", false);
        copy(NO_TCGPLAYER, "NONFOIL", false);
        copy(SOLD_CARD, "NONFOIL", true);

        TCGCSV.reset();
        TCGCSV.lastUpdated("2026-12-13T20:05:46+0000");
        TCGCSV.groups(1, "[{\"groupId\":23597,\"name\":\"Dominaria United\",\"abbreviation\":\"DMU\"},"
                + "{\"groupId\":5000,\"name\":\"Commander Masters\",\"abbreviation\":\"CMM\"}]");
        TCGCSV.prices(1, 23597, """
                [{"productId":284032,"marketPrice":71.35,"lowPrice":65.00,"subTypeName":"Normal"},
                 {"productId":284032,"marketPrice":88.10,"subTypeName":"Foil"},
                 {"productId":888,"marketPrice":5.00,"subTypeName":"Normal"},
                 {"productId":777,"marketPrice":2.00,"subTypeName":"Normal"}]
                """);
        TCGCSV.prices(1, 5000, """
                [{"productId":500,"marketPrice":3.00,"subTypeName":"Foil"},
                 {"productId":501,"marketPrice":12.50,"subTypeName":"Foil"}]
                """);
    }

    @Test
    void writesTcgplayerSnapshotsForActiveOwnedPairsOnly() {
        TcgcsvSyncResult result = sync.syncLatest();

        assertThat(result.status()).isEqualTo(TcgcsvSyncResult.Status.SYNCED);
        assertThat(result.buildDate()).isEqualTo(LocalDate.of(2026, 12, 13));
        assertThat(result.snapshotsWritten()).isEqualTo(3);
        assertThat(result.requests()).isEqualTo(4); // last-updated, groups, 2 x prices
        assertThat(snapshots()).containsExactlyInAnyOrder(
                Map.of("printing_id", SHEOLDRED, "finish", "NONFOIL", "amount", new BigDecimal("71.35")),
                Map.of("printing_id", SHEOLDRED, "finish", "FOIL", "amount", new BigDecimal("88.10")),
                Map.of("printing_id", ETCHED_CARD, "finish", "ETCHED", "amount", new BigDecimal("12.50")));
        assertThat(jdbc.queryForList(
                "SELECT DISTINCT source, currency, captured_date FROM price_snapshot"))
                .containsExactly(Map.of("source", "TCGPLAYER", "currency", "USD",
                        "captured_date", java.sql.Date.valueOf("2026-12-13")));
        assertThat(jdbc.queryForMap("SELECT status, snapshots_written, source_file_date, completed_at IS NOT NULL AS done"
                + " FROM bulk_refresh_log WHERE bulk_type = 'tcgcsv_prices'"))
                .containsEntry("status", "SUCCESS")
                .containsEntry("snapshots_written", 3)
                .containsEntry("source_file_date", java.sql.Date.valueOf("2026-12-13"))
                .containsEntry("done", true);
    }

    @Test
    void syncsEachBuildOnce() {
        sync.syncLatest();
        TCGCSV.requestedPaths.clear();

        TcgcsvSyncResult again = sync.syncLatest();

        assertThat(again.status()).isEqualTo(TcgcsvSyncResult.Status.ALREADY_SYNCED);
        assertThat(TCGCSV.requestedPaths).containsExactly("/last-updated.txt");
        assertThat(snapshots()).hasSize(3);
    }

    @Test
    void nextBuildAddsANewDayAndForceUpdatesTheSameDay() {
        sync.syncLatest();
        TCGCSV.prices(1, 23597, "[{\"productId\":284032,\"marketPrice\":69.99,\"subTypeName\":\"Normal\"}]");

        sync.sync(true);
        assertThat(amount(SHEOLDRED, "NONFOIL", "2026-12-13")).isEqualByComparingTo("69.99");

        TCGCSV.lastUpdated("2026-12-14T20:04:10+0000");
        assertThat(sync.syncLatest().status()).isEqualTo(TcgcsvSyncResult.Status.SYNCED);
        assertThat(amount(SHEOLDRED, "NONFOIL", "2026-12-14")).isEqualByComparingTo("69.99");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_snapshot", Integer.class)).isEqualTo(5);
    }

    @Test
    void doesNotContactTcgcsvWhenNothingOwnedHasAProductId() {
        jdbc.update("UPDATE card_copy SET removed_at = now()");

        TcgcsvSyncResult result = sync.syncLatest();

        assertThat(result.status()).isEqualTo(TcgcsvSyncResult.Status.NOTHING_OWNED);
        assertThat(TCGCSV.requestedPaths).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bulk_refresh_log", Integer.class)).isZero();
    }

    @Test
    void failedRunWritesNothingAndTheNextRunRetriesTheBuild() {
        TCGCSV.statuses.put("/tcgplayer/1/5000/prices", 503);

        assertThatThrownBy(() -> sync.syncLatest()).isInstanceOf(TcgcsvException.class);
        assertThat(snapshots()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM bulk_refresh_log", String.class)).isEqualTo("FAILED");

        TCGCSV.statuses.clear();
        assertThat(sync.syncLatest().status()).isEqualTo(TcgcsvSyncResult.Status.SYNCED);
        assertThat(snapshots()).hasSize(3);
    }

    private List<Map<String, Object>> snapshots() {
        return jdbc.queryForList("SELECT printing_id::text AS printing_id, finish, amount FROM price_snapshot");
    }

    private BigDecimal amount(String printingId, String finish, String date) {
        return jdbc.queryForObject("SELECT amount FROM price_snapshot WHERE printing_id = ?::uuid AND finish = ?"
                + " AND captured_date = ?::date", BigDecimal.class, printingId, finish, date);
    }

    private void printing(String id, String set, String number, String finishes, Integer tcgplayerId, Integer etchedId) {
        jdbc.update("""
                INSERT INTO card_printing (id, oracle_id, set_code, collector_number, rarity, layout, finishes,
                                           tcgplayer_id, tcgplayer_etched_id)
                VALUES (?::uuid, gen_random_uuid(), ?, ?, 'rare', 'normal', ?, ?, ?)
                """, id, set, number, finishes, tcgplayerId, etchedId);
    }

    private void copy(String printingId, String finish, boolean removed) {
        jdbc.update("INSERT INTO card_copy (user_id, printing_id, finish, removed_at) VALUES (?::uuid, ?::uuid, ?, "
                + (removed ? "now()" : "NULL") + ")", USER, printingId, finish);
    }

    private static FakeTcgcsv startFake() {
        try {
            return new FakeTcgcsv();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
