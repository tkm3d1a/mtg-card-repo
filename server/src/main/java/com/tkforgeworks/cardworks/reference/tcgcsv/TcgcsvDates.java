package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;

/** tcgcsv catalog timestamps carry no zone (TCGplayer's own format); read them as UTC. */
final class TcgcsvDates {

    private TcgcsvDates() {
    }

    static Instant instant(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(text.strip()).toInstant(ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    static LocalDate date(String text) {
        Instant instant = instant(text);
        return instant == null ? null : instant.atZone(ZoneOffset.UTC).toLocalDate();
    }
}
