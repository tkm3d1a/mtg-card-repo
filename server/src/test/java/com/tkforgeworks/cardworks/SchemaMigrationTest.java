package com.tkforgeworks.cardworks;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Boots the full context against a real Postgres, which runs the Flyway migrations and
 * Hibernate schema validation, then checks the Postgres-specific parts of the V1 port.
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class SchemaMigrationTest {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer(DockerImageName.parse("postgres:16-alpine"));

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void createsAllTables() {
        List<String> tables = jdbc.queryForList(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
                String.class);

        assertThat(tables).contains(
                "card_set", "card_printing", "card_face", "price_snapshot", "bulk_refresh_log",
                "app_user", "scan_session", "ingest_event", "card_copy", "collection_valuation",
                "tcgplayer_group", "sealed_product", "sealed_price_snapshot", "sealed_copy");
    }

    @Test
    void installsTrigramExtensionAndIndex() {
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'", Integer.class))
                .isEqualTo(1);
        assertThat(indexDef("idx_face_name_norm_trgm")).contains("gin", "gin_trgm_ops");
    }

    @Test
    void activeCopyIndexIsPartial() {
        assertThat(indexDef("idx_copy_user_active")).contains("WHERE (removed_at IS NULL)");
        assertThat(indexDef("idx_sealed_copy_user_active")).contains("WHERE (removed_at IS NULL)");
    }

    @Test
    void sealedNamesAreTrigramSearchable() {
        assertThat(indexDef("idx_sealed_name_trgm")).contains("gin", "gin_trgm_ops");
    }

    @Test
    void trigramSimilarityFindsFaceByOcrName() {
        jdbc.update("INSERT INTO card_set (code, name, set_type, card_count) VALUES ('grn', 'Guilds of Ravnica', 'expansion', 259)");
        jdbc.update("""
                INSERT INTO card_printing (id, oracle_id, set_code, collector_number, rarity, layout, finishes)
                VALUES ('00000000-0000-0000-0000-000000000230', '00000000-0000-0000-0000-0000000000aa',
                        'grn', '230', 'uncommon', 'split', 'nonfoil,foil')
                """);
        jdbc.update("""
                INSERT INTO card_face (printing_id, face_index, name, name_norm)
                VALUES ('00000000-0000-0000-0000-000000000230', 0, 'Status', 'status'),
                       ('00000000-0000-0000-0000-000000000230', 1, 'Statue', 'statue')
                """);

        String best = jdbc.queryForObject(
                "SELECT name FROM card_face ORDER BY similarity(name_norm, ?) DESC LIMIT 1",
                String.class, "5tatue"); // OCR read S as 5

        assertThat(best).isEqualTo("Statue");
    }

    private String indexDef(String name) {
        return jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = ?", String.class, name);
    }
}
