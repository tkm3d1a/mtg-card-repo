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

    /** Password auth + stateless JWT (PRD §9). */
    public record Auth(
            String jwtSecret,
            @DefaultValue("24h") Duration tokenTtl,
            @DefaultValue("10") int bcryptStrength) {
    }
}
