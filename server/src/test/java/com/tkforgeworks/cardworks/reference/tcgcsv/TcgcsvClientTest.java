package com.tkforgeworks.cardworks.reference.tcgcsv;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import com.tkforgeworks.cardworks.common.config.CardworksProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TcgcsvClientTest {

    FakeTcgcsv server;
    TcgcsvClient client;

    @BeforeEach
    void start() throws Exception {
        server = new FakeTcgcsv();
        var tcgcsv = new CardworksProperties.Tcgcsv(true, "0 30 4 * * *", server.baseUrl(), 1, true,
                Duration.ZERO, Duration.ofSeconds(5), "cardworks-test/1.0");
        var properties = new CardworksProperties(null, null, null, tcgcsv, null);
        client = new TcgcsvClient(properties, JsonMapper.builder().build());
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void parsesTheBuildTimestampInBothOffsetStyles() {
        assertThat(TcgcsvClient.parseBuildTimestamp("2026-10-29T20:06:01+0000"))
                .isEqualTo(Instant.parse("2026-10-29T20:06:01Z"));
        assertThat(TcgcsvClient.parseBuildTimestamp("2026-10-29T20:06:01.123+00:00"))
                .isEqualTo(Instant.parse("2026-10-29T20:06:01.123Z"));
    }

    @Test
    void readsLastUpdatedGroupsAndPricesWithItsUserAgent() {
        server.lastUpdated("2026-12-13T20:05:46+0000\n");
        server.groups(1, """
                [{"groupId":23597,"name":"Dominaria United","abbreviation":"DMU","isSupplemental":false,
                  "publishedOn":"2022-09-09T00:00:00","modifiedOn":"2026-12-01T00:00:00","categoryId":1}]
                """);
        server.prices(1, 23597, """
                [{"productId":284032,"lowPrice":65.0,"midPrice":72.5,"highPrice":150.0,"marketPrice":71.35,
                  "directLowPrice":null,"subTypeName":"Normal"}]
                """);

        assertThat(client.lastUpdated()).isEqualTo(Instant.parse("2026-12-13T20:05:46Z"));
        assertThat(client.groups(1)).containsExactly(new TcgcsvGroup(23597, "Dominaria United", "DMU",
                "2022-09-09T00:00:00", "2026-12-01T00:00:00"));
        assertThat(client.prices(1, 23597)).singleElement().satisfies(p -> {
            assertThat(p.productId()).isEqualTo(284032);
            assertThat(p.subTypeName()).isEqualTo("Normal");
            assertThat(p.marketPrice()).isEqualByComparingTo(new BigDecimal("71.35"));
            assertThat(p.directLowPrice()).isNull();
        });
        assertThat(server.userAgents).containsOnly("cardworks-test/1.0");
        assertThat(client.requestCount()).isEqualTo(3);
    }

    @Test
    void readsProductsAndTellsSealedFromSingles() {
        server.products(1, 23597, """
                [{"productId":284032,"groupId":23597,"name":"Sheoldred, the Apocalypse","cleanName":"Sheoldred the Apocalypse",
                  "imageUrl":"https://tcgplayer-cdn.tcgplayer.com/product/284032_200w.jpg","categoryId":1,
                  "url":"https://www.tcgplayer.com/product/284032","modifiedOn":"2026-11-02T14:10:22.317",
                  "presaleInfo":{"isPresale":false,"releasedOn":null,"note":null},
                  "extendedData":[{"name":"Rarity","displayName":"Rarity","value":"M"},
                                  {"name":"Number","displayName":"Card Number","value":"107"}]},
                 {"productId":281270,"groupId":23597,"name":"Dominaria United Set Booster Box","cleanName":"Dominaria United Set Booster Box",
                  "imageUrl":"https://tcgplayer-cdn.tcgplayer.com/product/281270_200w.jpg","categoryId":1,
                  "url":"https://www.tcgplayer.com/product/281270","modifiedOn":"2026-10-01T00:00:00",
                  "presaleInfo":{"isPresale":false,"releasedOn":"2022-09-09T00:00:00","note":null},
                  "extendedData":[{"name":"UPC","displayName":"UPC","value":" 195166181189 "}]}]
                """);

        var products = client.products(1, 23597);

        assertThat(products).extracting(TcgcsvProduct::isSealed).containsExactly(false, true);
        assertThat(products.get(1).upc()).isEqualTo("195166181189");
        assertThat(products.get(0).upc()).isNull();
        assertThat(TcgcsvDates.date(products.get(1).presaleInfo().releasedOn())).hasToString("2022-09-09");
        assertThat(TcgcsvDates.instant(products.get(0).modifiedOn())).hasToString("2026-11-02T14:10:22.317Z");
    }

    @Test
    void failsOnHttpErrors() {
        assertThatThrownBy(() -> client.groups(1))
                .isInstanceOf(TcgcsvException.class)
                .hasMessageContaining("HTTP 404");
    }

    @Test
    void failsWhenTcgcsvReportsFailure() {
        server.bodies.put("/tcgplayer/1/groups", "{\"success\":false,\"errors\":[\"boom\"],\"results\":[]}");

        assertThatThrownBy(() -> client.groups(1))
                .isInstanceOf(TcgcsvException.class)
                .hasMessageContaining("boom");
    }
}
