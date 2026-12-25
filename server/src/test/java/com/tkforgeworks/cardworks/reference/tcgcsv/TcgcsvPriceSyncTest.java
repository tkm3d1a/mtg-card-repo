package com.tkforgeworks.cardworks.reference.tcgcsv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.tkforgeworks.cardworks.common.config.CardworksProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * End-to-end sync against real Postgres (Flyway V1–V3) and an in-process fake tcgcsv.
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

    static final int DMU = 23597;
    static final int CMM = 5000;
    static final int DMU_BOX = 281270;
    static final int CMM_COLLECTOR = 450000;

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

    @Autowired
    TransactionTemplate tx;

    @Autowired
    SealedCatalogSync catalog;

    @Autowired
    TcgcsvClient client;

    @Autowired
    CardworksProperties properties;

    @AfterAll
    static void stopFake() {
        TCGCSV.close();
    }

    @BeforeEach
    void seed() {
        jdbc.execute("TRUNCATE price_snapshot, sealed_price_snapshot, sealed_copy, sealed_product, tcgplayer_group, "
                + "bulk_refresh_log, card_copy, ingest_event, scan_session, collection_valuation, app_user, "
                + "card_face, card_printing, card_set CASCADE");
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
        groups("2026-12-01T00:00:00", "2026-11-20T00:00:00");
        TCGCSV.products(1, DMU, """
                [{"productId":284032,"groupId":23597,"name":"Sheoldred, the Apocalypse",
                  "extendedData":[{"name":"Rarity","value":"M"},{"name":"Number","value":"107"}]},
                 {"productId":281270,"groupId":23597,"name":"Dominaria United Set Booster Box",
                  "url":"https://www.tcgplayer.com/product/281270","modifiedOn":"2026-10-01T00:00:00",
                  "presaleInfo":{"isPresale":false,"releasedOn":"2022-09-09T00:00:00"},
                  "extendedData":[{"name":"UPC","value":"195166181189"}]}]
                """);
        TCGCSV.products(1, CMM, """
                [{"productId":450000,"groupId":5000,"name":"Commander Masters Collector Booster Box","extendedData":[]}]
                """);
        TCGCSV.prices(1, DMU, """
                [{"productId":284032,"marketPrice":71.35,"lowPrice":65.00,"subTypeName":"Normal"},
                 {"productId":284032,"marketPrice":88.10,"subTypeName":"Foil"},
                 {"productId":888,"marketPrice":5.00,"subTypeName":"Normal"},
                 {"productId":777,"marketPrice":2.00,"subTypeName":"Normal"},
                 {"productId":281270,"marketPrice":206.15,"subTypeName":"Normal"}]
                """);
        TCGCSV.prices(1, CMM, """
                [{"productId":500,"marketPrice":3.00,"subTypeName":"Foil"},
                 {"productId":501,"marketPrice":12.50,"subTypeName":"Foil"},
                 {"productId":450000,"marketPrice":771.49,"subTypeName":"Normal"}]
                """);
    }

    @Test
    void writesCardSnapshotsForActiveOwnedPairsAndLoadsTheSealedCatalog() {
        TcgcsvSyncResult result = sync.syncLatest();

        assertThat(result.status()).isEqualTo(TcgcsvSyncResult.Status.SYNCED);
        assertThat(result.buildDate()).isEqualTo(LocalDate.of(2026, 12, 13));
        assertThat(result.snapshotsWritten()).isEqualTo(3);
        assertThat(result.sealedProductsUpserted()).isEqualTo(2);
        assertThat(result.requests()).isEqualTo(6); // last-updated, groups, 2 x products, 2 x prices
        assertThat(snapshots()).containsExactlyInAnyOrder(
                Map.of("printing_id", SHEOLDRED, "finish", "NONFOIL", "amount", new BigDecimal("71.35")),
                Map.of("printing_id", SHEOLDRED, "finish", "FOIL", "amount", new BigDecimal("88.10")),
                Map.of("printing_id", ETCHED_CARD, "finish", "ETCHED", "amount", new BigDecimal("12.50")));
        assertThat(jdbc.queryForList(
                "SELECT DISTINCT source, currency, captured_date FROM price_snapshot"))
                .containsExactly(Map.of("source", "TCGPLAYER", "currency", "USD",
                        "captured_date", Date.valueOf("2026-12-13")));

        assertThat(jdbc.queryForList("SELECT tcgplayer_product_id, name_norm, upc, released_on, group_id"
                + " FROM sealed_product ORDER BY tcgplayer_product_id"))
                .containsExactly(
                        row("tcgplayer_product_id", DMU_BOX, "name_norm", "dominaria united set booster box",
                                "upc", "195166181189", "released_on", Date.valueOf("2022-09-09"), "group_id", DMU),
                        row("tcgplayer_product_id", CMM_COLLECTOR, "name_norm", "commander masters collector booster box",
                                "upc", null, "released_on", null, "group_id", CMM));
        assertThat(jdbc.queryForList("SELECT set_code FROM tcgplayer_group ORDER BY group_id", String.class))
                .containsExactly("cmm", "dmu");

        assertThat(jdbc.queryForMap("SELECT status, snapshots_written, sealed_upserted, source_file_date,"
                + " completed_at IS NOT NULL AS done FROM bulk_refresh_log WHERE bulk_type = 'tcgcsv_prices'"))
                .containsEntry("status", "SUCCESS")
                .containsEntry("snapshots_written", 3)
                .containsEntry("sealed_upserted", 2)
                .containsEntry("source_file_date", Date.valueOf("2026-12-13"))
                .containsEntry("done", true);
    }

    @Test
    void pricesActiveOwnedSealedItems() {
        sync.syncLatest();
        ownSealed(DMU_BOX, false);
        ownSealed(DMU_BOX, false);
        ownSealed(CMM_COLLECTOR, true); // opened: no longer valued
        TCGCSV.requestedPaths.clear();

        TcgcsvSyncResult result = sync.sync(true);

        assertThat(result.sealedSnapshotsWritten()).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT p.tcgplayer_product_id, s.amount, s.source, s.currency, s.captured_date"
                + " FROM sealed_price_snapshot s JOIN sealed_product p ON p.id = s.sealed_product_id"))
                .containsExactly(row("tcgplayer_product_id", DMU_BOX, "amount", new BigDecimal("206.15"),
                        "source", "TCGPLAYER", "currency", "USD", "captured_date", Date.valueOf("2026-12-13")));
        // Catalog unchanged since the first run: no product lists fetched again.
        assertThat(TCGCSV.requestedPaths).noneMatch(p -> p.endsWith("/products"));
    }

    @Test
    void sealedOnlyCollectionsFetchPricesForOwnedGroupsOnly() {
        jdbc.update("UPDATE card_copy SET removed_at = now()");
        sync.syncLatest();
        ownSealed(CMM_COLLECTOR, false);
        TCGCSV.requestedPaths.clear();

        sync.sync(true);

        assertThat(TCGCSV.requestedPaths).containsExactly(
                "/last-updated.txt", "/tcgplayer/1/groups", "/tcgplayer/1/5000/prices");
        assertThat(jdbc.queryForObject("SELECT amount FROM sealed_price_snapshot", BigDecimal.class))
                .isEqualByComparingTo("771.49");
    }

    @Test
    void refetchesProductsOnlyForGroupsTcgplayerChanged() {
        sync.syncLatest();
        TCGCSV.lastUpdated("2026-12-14T20:04:10+0000");
        groups("2026-12-01T00:00:00", "2026-12-14T09:00:00");
        TCGCSV.products(1, CMM, """
                [{"productId":450000,"groupId":5000,"name":"Commander Masters Collector Booster Box","extendedData":[]},
                 {"productId":450001,"groupId":5000,"name":"Commander Masters Commander Deck: Eldrazi Unbound","extendedData":[]}]
                """);
        TCGCSV.requestedPaths.clear();

        TcgcsvSyncResult result = sync.syncLatest();

        assertThat(result.sealedProductsUpserted()).isEqualTo(2);
        assertThat(TCGCSV.requestedPaths).filteredOn(p -> p.endsWith("/products"))
                .containsExactly("/tcgplayer/1/5000/products");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM sealed_product", Integer.class)).isEqualTo(3);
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
        TCGCSV.prices(1, DMU, "[{\"productId\":284032,\"marketPrice\":69.99,\"subTypeName\":\"Normal\"}]");

        sync.sync(true);
        assertThat(amount(SHEOLDRED, "NONFOIL", "2026-12-13")).isEqualByComparingTo("69.99");

        TCGCSV.lastUpdated("2026-12-14T20:04:10+0000");
        assertThat(sync.syncLatest().status()).isEqualTo(TcgcsvSyncResult.Status.SYNCED);
        assertThat(amount(SHEOLDRED, "NONFOIL", "2026-12-14")).isEqualByComparingTo("69.99");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM price_snapshot", Integer.class)).isEqualTo(5);
    }

    @Test
    void withNothingOwnedOnlyTheCatalogIsFetched() {
        jdbc.update("UPDATE card_copy SET removed_at = now()");

        TcgcsvSyncResult result = sync.syncLatest();

        assertThat(result.status()).isEqualTo(TcgcsvSyncResult.Status.SYNCED);
        assertThat(result.sealedProductsUpserted()).isEqualTo(2);
        assertThat(TCGCSV.requestedPaths).noneMatch(p -> p.endsWith("/prices"));
    }

    @Test
    void withTheCatalogOffAndNothingOwnedTcgcsvIsNotContacted() {
        jdbc.update("UPDATE card_copy SET removed_at = now()");
        var t = properties.tcgcsv();
        var off = new CardworksProperties(properties.resolve(), properties.scryfall(), properties.refresh(),
                new CardworksProperties.Tcgcsv(t.enabled(), t.cron(), t.baseUrl(), t.categoryId(), false,
                        t.requestSpacing(), t.requestTimeout(), t.userAgent()),
                properties.auth());

        TcgcsvSyncResult result = new TcgcsvPriceSync(client, jdbc, tx, catalog, off).syncLatest();

        assertThat(result.status()).isEqualTo(TcgcsvSyncResult.Status.NOTHING_OWNED);
        assertThat(TCGCSV.requestedPaths).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM bulk_refresh_log", Integer.class)).isZero();
    }

    @Test
    void failedRunWritesNoPricesAndTheNextRunRetriesTheBuild() {
        TCGCSV.statuses.put("/tcgplayer/1/5000/prices", 503);

        assertThatThrownBy(() -> sync.syncLatest()).isInstanceOf(TcgcsvException.class);
        assertThat(snapshots()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT status FROM bulk_refresh_log", String.class)).isEqualTo("FAILED");

        TCGCSV.statuses.clear();
        assertThat(sync.syncLatest().status()).isEqualTo(TcgcsvSyncResult.Status.SYNCED);
        assertThat(snapshots()).hasSize(3);
    }

    private void groups(String dmuModified, String cmmModified) {
        TCGCSV.groups(1, "[{\"groupId\":23597,\"name\":\"Dominaria United\",\"abbreviation\":\"DMU\","
                + "\"publishedOn\":\"2022-09-09T00:00:00\",\"modifiedOn\":\"" + dmuModified + "\"},"
                + "{\"groupId\":5000,\"name\":\"Commander Masters\",\"abbreviation\":\"CMM\","
                + "\"modifiedOn\":\"" + cmmModified + "\"}]");
    }

    private static Map<String, Object> row(Object... keysAndValues) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            map.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return map;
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

    private void ownSealed(int tcgplayerProductId, boolean removed) {
        jdbc.update("INSERT INTO sealed_copy (user_id, sealed_product_id, removed_at) SELECT ?::uuid, id, "
                + (removed ? "now()" : "NULL") + " FROM sealed_product WHERE tcgplayer_product_id = ?",
                USER, tcgplayerProductId);
    }

    private static FakeTcgcsv startFake() {
        try {
            return new FakeTcgcsv();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
