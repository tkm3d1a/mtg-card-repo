-- ============================================================================
-- Cardworks — V2: TCGplayer product ids on printings
--
-- Join key for the tcgcsv.com daily TCGplayer price feed (price_snapshot rows
-- with source = 'TCGPLAYER'). Scryfall's bulk objects carry both ids, so the
-- reference seed fills them on every upsert:
--   tcgplayer_id         -> Scryfall `tcgplayer_id`; TCGplayer subtypes
--                           'Normal' (NONFOIL) and 'Foil' (FOIL)
--   tcgplayer_etched_id  -> Scryfall `tcgplayer_etched_id`; the separate
--                           TCGplayer product for the etched finish (ETCHED)
-- Nullable: many printings (digital, non-English, some promos) have no
-- TCGplayer product. Not unique: Scryfall occasionally maps more than one
-- printing to the same product.
-- ============================================================================

ALTER TABLE card_printing
    ADD COLUMN tcgplayer_id        integer NULL,
    ADD COLUMN tcgplayer_etched_id integer NULL;

CREATE INDEX idx_printing_tcgplayer        ON card_printing (tcgplayer_id)        WHERE tcgplayer_id IS NOT NULL;
CREATE INDEX idx_printing_tcgplayer_etched ON card_printing (tcgplayer_etched_id) WHERE tcgplayer_etched_id IS NOT NULL;
