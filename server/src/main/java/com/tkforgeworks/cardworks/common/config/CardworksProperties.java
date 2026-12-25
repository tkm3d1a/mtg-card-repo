package com.tkforgeworks.cardworks.common.config;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * All tunables under {@code cardworks.*}. Score weights, band thresholds, schedules and
 * Scryfall pacing are configuration, not constants (PRD §10).
 */
@ConfigurationProperties(prefix = "cardworks")
public record CardworksProperties(
        @DefaultValue Resolve resolve,
        @DefaultValue Scryfall scryfall,
        @DefaultValue Refresh refresh,
        @DefaultValue Tcgcsv tcgcsv,
        @DefaultValue Auth auth) {

    /** Resolve banding (PRD §7.2). Expect tuning from ingest_event data. */
    public record Resolve(
            @DefaultValue("0.90") double autoConfirmMin,
            @DefaultValue("0.50") double candidateMin,
            @DefaultValue("8") int maxCandidates) {
    }

    /** Scryfall access: nightly bulk download plus rare on-demand fallback fetches. */
    public record Scryfall(
            @DefaultValue("https://api.scryfall.com") URI baseUrl,
            @DefaultValue("default_cards") String bulkType,
            @DefaultValue("100ms") Duration requestSpacing,
            @DefaultValue("cardworks/0.1 (self-hosted)") String userAgent) {
    }

    /** Nightly reference + price + valuation refresh (PRD §7.5). */
    public record Refresh(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("0 0 4 * * *") String cron,
            @DefaultValue("./data/bulk") Path workDir) {
    }

    /**
     * Daily TCGplayer prices from tcgcsv.com ({@code price_snapshot} and
     * {@code sealed_price_snapshot}, source TCGPLAYER), plus the sealed product catalog.
     * tcgcsv asks for one sync a day, spaced requests and an identifying User-Agent.
     * Category 1 is Magic; 3 is Pokemon.
     */
    public record Tcgcsv(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("0 30 4 * * *") String cron,
            @DefaultValue("https://tcgcsv.com") URI baseUrl,
            @DefaultValue("1") int categoryId,
            @DefaultValue("true") boolean sealedCatalog,
            @DefaultValue("150ms") Duration requestSpacing,
            @DefaultValue("30s") Duration requestTimeout,
            @DefaultValue("cardworks/0.1 (self-hosted collection tracker)") String userAgent) {
    }

    /** Password auth + stateless JWT (PRD §9). */
    public record Auth(
            String jwtSecret,
            @DefaultValue("24h") Duration tokenTtl,
            @DefaultValue("10") int bcryptStrength) {
    }
}
