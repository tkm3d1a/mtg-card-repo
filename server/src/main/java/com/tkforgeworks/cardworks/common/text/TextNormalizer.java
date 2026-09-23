package com.tkforgeworks.cardworks.common.text;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Matching normalization for card names and type lines.
 *
 * <p>This single implementation computes {@code card_face.name_norm} / {@code type_norm} at
 * seed time <em>and</em> normalizes OCR'd fields at scan time. The two must never diverge, so
 * both paths call this class.
 *
 * <p>Rules, in order: fold ligatures (Æ → ae), strip accents, casefold, turn every dash
 * variant into a space, drop remaining punctuation/symbols, collapse whitespace.
 */
public final class TextNormalizer {

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern DASHES = Pattern.compile("[\\-\\u2010-\\u2015\\u2212\\uFE58\\uFE63\\uFF0D]");
    private static final Pattern NOT_ALNUM_OR_SPACE = Pattern.compile("[^\\p{L}\\p{N}\\s]");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private TextNormalizer() {
    }

    /**
     * Normalizes {@code input} for matching; returns {@code null} for {@code null} input.
     */
    public static String normalize(String input) {
        if (input == null) {
            return null;
        }
        String s = input
                .replace("Æ", "Ae").replace("æ", "ae")
                .replace("Œ", "Oe").replace("œ", "oe");
        s = COMBINING_MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll("");
        s = s.toLowerCase(Locale.ROOT);
        s = DASHES.matcher(s).replaceAll(" ");
        s = NOT_ALNUM_OR_SPACE.matcher(s).replaceAll("");
        return WHITESPACE.matcher(s).replaceAll(" ").strip();
    }
}
