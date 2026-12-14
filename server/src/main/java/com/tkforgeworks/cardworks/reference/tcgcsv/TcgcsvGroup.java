package com.tkforgeworks.cardworks.reference.tcgcsv;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** A TCGplayer group (a set, for Magic) from {@code /tcgplayer/{categoryId}/groups}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TcgcsvGroup(int groupId, String name, String abbreviation) {
}
