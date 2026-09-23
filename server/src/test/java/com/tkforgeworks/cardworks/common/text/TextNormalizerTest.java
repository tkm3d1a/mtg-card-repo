package com.tkforgeworks.cardworks.common.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TextNormalizerTest {

    @ParameterizedTest(name = "[{index}] \"{0}\" -> \"{1}\"")
    @CsvSource(delimiter = '|', textBlock = """
            Sheoldred, the Apocalypse                   | sheoldred the apocalypse
            Lim-Dûl's Vault                             | lim duls vault
            Æther Vial                                  | aether vial
            Séance                                      | seance
            Status                                      | status
            '  Jötun   Grunt '                          | jotun grunt
            Legendary Creature — Phyrexian Praetor      | legendary creature phyrexian praetor
            Legendary Creature - Phyrexian Praetor      | legendary creature phyrexian praetor
            Legendary Creature – Phyrexian Praetor      | legendary creature phyrexian praetor
            Kongming, "Sleeping Dragon"                 | kongming sleeping dragon
            """)
    void normalizes(String input, String expected) {
        assertThat(TextNormalizer.normalize(input)).isEqualTo(expected);
    }

    @Test
    void ocrDashVariantsMatchOracleTypeLine() {
        String oracle = "Legendary Creature — Phyrexian Praetor";
        String ocr = "Legendary Creature - Phyrexian Praetor";
        assertThat(TextNormalizer.normalize(ocr)).isEqualTo(TextNormalizer.normalize(oracle));
    }

    @Test
    void nullStaysNull() {
        assertThat(TextNormalizer.normalize(null)).isNull();
    }
}
