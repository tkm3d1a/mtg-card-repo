package com.tkforgeworks.cardworks.common;

import java.util.Locale;

/**
 * Physical finish of a copy / price series. Stored as VARCHAR; must be one of the values a
 * printing lists in {@code card_printing.finishes}.
 */
public enum Finish {
    NONFOIL,
    FOIL,
    ETCHED;

    /** Maps a Scryfall finish token ({@code nonfoil}, {@code foil}, {@code etched}). */
    public static Finish fromScryfall(String token) {
        return valueOf(token.trim().toUpperCase(Locale.ROOT));
    }
}
