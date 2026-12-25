package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** The {@code {success, errors, results}} wrapper tcgcsv keeps from the TCGplayer API. */
@JsonIgnoreProperties(ignoreUnknown = true)
record TcgcsvEnvelope<T>(boolean success, List<Object> errors, List<T> results) {
}
