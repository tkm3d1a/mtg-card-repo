package com.tkforgeworks.cardworks.reference.tcgcsv;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * A TCGplayer group (a set, for Magic) from {@code /tcgplayer/{categoryId}/groups}. Dates are
 * tcgcsv's zone-less timestamps such as {@code 2022-09-09T00:00:00}; see {@link TcgcsvDates}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TcgcsvGroup(int groupId, String name, String abbreviation, String publishedOn, String modifiedOn) {
}
