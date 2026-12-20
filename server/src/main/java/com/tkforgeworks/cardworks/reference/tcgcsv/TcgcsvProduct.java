package com.tkforgeworks.cardworks.reference.tcgcsv;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** A TCGplayer product from {@code /tcgplayer/{categoryId}/{groupId}/products}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TcgcsvProduct(
        int productId,
        int groupId,
        String name,
        String imageUrl,
        String url,
        String modifiedOn,
        PresaleInfo presaleInfo,
        List<ExtendedData> extendedData) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PresaleInfo(boolean isPresale, String releasedOn) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExtendedData(String name, String value) {
    }

    /**
     * Sealed product (boxes, packs, bundles, decks) is what lists neither a collector
     * {@code Number} nor a {@code Rarity}; every single lists both.
     */
    public boolean isSealed() {
        return extended("Number") == null && extended("Rarity") == null;
    }

    /** The product's barcode, when TCGplayer lists one. */
    public String upc() {
        return extended("UPC");
    }

    private String extended(String key) {
        if (extendedData == null) {
            return null;
        }
        return extendedData.stream()
                .filter(e -> key.equalsIgnoreCase(e.name()) && e.value() != null && !e.value().isBlank())
                .map(e -> e.value().strip())
                .findFirst()
                .orElse(null);
    }
}
