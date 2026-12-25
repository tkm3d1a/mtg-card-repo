package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.math.BigDecimal;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * One price row from {@code /tcgplayer/{categoryId}/{groupId}/prices}: a TCGplayer product in
 * one subtype ({@code Normal}, {@code Foil}, ...). Any price may be null.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TcgcsvPrice(
        int productId,
        String subTypeName,
        BigDecimal lowPrice,
        BigDecimal midPrice,
        BigDecimal highPrice,
        BigDecimal marketPrice,
        BigDecimal directLowPrice) {
}
