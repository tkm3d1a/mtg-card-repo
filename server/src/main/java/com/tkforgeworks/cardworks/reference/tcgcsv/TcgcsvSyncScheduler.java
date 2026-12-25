package com.tkforgeworks.cardworks.reference.tcgcsv;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the tcgcsv price sync on {@code cardworks.tcgcsv.cron}. tcgcsv rebuilds around
 * 20:00 UTC, so any time between then and the next evening picks up that day's build.
 * Turn it off with {@code cardworks.tcgcsv.enabled=false}.
 */
@Component
@ConditionalOnProperty(prefix = "cardworks.tcgcsv", name = "enabled", havingValue = "true", matchIfMissing = true)
class TcgcsvSyncScheduler {

    private static final Logger log = LoggerFactory.getLogger(TcgcsvSyncScheduler.class);

    private final TcgcsvPriceSync sync;

    TcgcsvSyncScheduler(TcgcsvPriceSync sync) {
        this.sync = sync;
    }

    @Scheduled(cron = "${cardworks.tcgcsv.cron:0 30 4 * * *}")
    void nightly() {
        try {
            sync.syncLatest();
        } catch (RuntimeException e) {
            log.error("tcgcsv price sync failed; the next run retries this build", e);
        }
    }
}
