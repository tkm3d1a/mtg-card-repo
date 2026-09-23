-- ============================================================================
-- MTG Collection Tracker — initial schema (Flyway V1)
-- Target: MariaDB 11.4+ (native UUID type, enforced CHECK constraints).
--   If deploying to MariaDB < 10.7, replace UUID columns with CHAR(36).
-- Charset: utf8mb4 everywhere (card names include accented/unicode chars).
-- Spring config: spring.jpa.hibernate.ddl-auto=validate  (Flyway owns DDL).
--
-- Model split:
--   REFERENCE side  (card_set, card_printing, card_face, price_snapshot,
--                    bulk_refresh_log) — seeded/refreshed from Scryfall bulk
--                    data. Refresh is UPSERT ONLY: never truncate or delete,
--                    collection rows FK into card_printing.
--   COLLECTION side (app_user, card_copy, scan_session, ingest_event,
--                    collection_valuation) — user-owned, never touched by
--                    the seed job.
-- ============================================================================

-- ---------------------------------------------------------------------------
-- REFERENCE: sets
-- Serves: set-code vocabulary for OCR snapping, card_count for the /total
-- fingerprint (era Tier 2), parent link for token-set collision checks.
-- ---------------------------------------------------------------------------
CREATE TABLE card_set (
    code            VARCHAR(8)    NOT NULL,
    name            VARCHAR(255)  NOT NULL,
    set_type        VARCHAR(32)   NOT NULL,                 -- expansion, token, promo, ...
    card_count      INT           NOT NULL DEFAULT 0,
    parent_set_code VARCHAR(8)    NULL,                     -- e.g. tdmu -> dmu
    released_at     DATE          NULL,
    digital         BOOLEAN       NOT NULL DEFAULT FALSE,   -- exclude from candidate gen
    icon_svg_uri    VARCHAR(512)  NULL,
    PRIMARY KEY (code),
    CONSTRAINT fk_set_parent FOREIGN KEY (parent_set_code) REFERENCES card_set (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- REFERENCE: printings
-- PK is the Scryfall printing id (stable across reseeds — collection FKs
-- depend on this). Lookup hot path is (set_code, collector_number, lang).
-- Legalities are oracle-level data denormalized as JSON: formats churn, and
-- a column-per-format table means a migration every time WotC invents one.
-- ---------------------------------------------------------------------------
CREATE TABLE card_printing (
    id                       UUID          NOT NULL,        -- Scryfall printing id
    oracle_id                UUID          NOT NULL,        -- groups printings of one card
    set_code                 VARCHAR(8)    NOT NULL,
    collector_number         VARCHAR(20)   NOT NULL,        -- raw: '262', '262s', 'DMU-262'
    collector_number_numeric INT           NULL,            -- derived at seed, for set-order sort
    lang                     VARCHAR(5)    NOT NULL DEFAULT 'en',
    rarity                   VARCHAR(16)   NOT NULL,        -- verifier: rarity-letter veto
    layout                   VARCHAR(32)   NOT NULL,        -- normal, split, transform, ...
    released_at              DATE          NULL,
    cmc                      DECIMAL(9,1)  NULL,
    color_identity           VARCHAR(16)   NULL,            -- e.g. 'B,G'
    finishes                 VARCHAR(64)   NOT NULL,        -- csv: 'nonfoil,foil,etched'
    promo_types              VARCHAR(255)  NULL,            -- csv, e.g. 'prerelease'
    legalities               JSON          NULL,
    scryfall_updated_at      TIMESTAMP     NULL,            -- from bulk file, drives upsert skip
    PRIMARY KEY (id),
    UNIQUE KEY uq_printing_lookup (set_code, collector_number, lang),
    KEY idx_printing_oracle (oracle_id),
    CONSTRAINT fk_printing_set FOREIGN KEY (set_code) REFERENCES card_set (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- REFERENCE: faces
-- ALWAYS materialized — single-faced cards get exactly one row. The resolver
-- iterates faces uniformly (no layout branches): OCR name/type are scored
-- against name_norm/type_norm, best face wins. _norm columns are precomputed
-- at seed time (casefold, strip accents/punctuation, unify dashes).
-- Images live here because confirm-UI and DFC backs are per-face.
-- ---------------------------------------------------------------------------
CREATE TABLE card_face (
    id               UUID          NOT NULL,                -- app-generated
    printing_id      UUID          NOT NULL,
    face_index       TINYINT       NOT NULL,                -- 0 for single-faced
    name             VARCHAR(255)  NOT NULL,
    type_line        VARCHAR(255)  NULL,
    name_norm        VARCHAR(255)  NOT NULL,                -- verifier: name confirms
    type_norm        VARCHAR(255)  NULL,                    -- verifier: type vetoes
    mana_cost        VARCHAR(80)   NULL,
    oracle_text      TEXT          NULL,
    power            VARCHAR(8)    NULL,                    -- string: '*', '1+*'
    toughness        VARCHAR(8)    NULL,
    image_uri_small  VARCHAR(512)  NULL,
    image_uri_normal VARCHAR(512)  NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_face (printing_id, face_index),
    KEY idx_face_name_norm (name_norm),                     -- Tier 2/3 name-primary resolve
    CONSTRAINT fk_face_printing FOREIGN KEY (printing_id) REFERENCES card_printing (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- REFERENCE: price history (long format)
-- One row per (printing, finish, source, currency, day). Multi-source by
-- design: Scryfall daily bulk is the default feed; TCGplayer/Card Kingdom/
-- MANUAL slot in later as new source values, no schema change. Never blend
-- sources into one series when charting. No row is written when a source has
-- no price (amount is NOT NULL — absence of a row means absence of a price).
-- ---------------------------------------------------------------------------
CREATE TABLE price_snapshot (
    id            BIGINT        NOT NULL AUTO_INCREMENT,
    printing_id   UUID          NOT NULL,
    finish        VARCHAR(16)   NOT NULL,                   -- NONFOIL / FOIL / ETCHED
    source        VARCHAR(24)   NOT NULL,                   -- SCRYFALL / TCGPLAYER / MANUAL / ...
    currency      CHAR(3)       NOT NULL,                   -- USD / EUR / TIX
    captured_date DATE          NOT NULL,
    amount        DECIMAL(12,2) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_snapshot (printing_id, finish, source, currency, captured_date),
    CONSTRAINT ck_snapshot_finish CHECK (finish IN ('NONFOIL','FOIL','ETCHED')),
    CONSTRAINT fk_snapshot_printing FOREIGN KEY (printing_id) REFERENCES card_printing (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- REFERENCE: bulk refresh audit
-- One row per seed/refresh run; answers "when was my data last updated,
-- did it work" for the UI and for debugging.
-- ---------------------------------------------------------------------------
CREATE TABLE bulk_refresh_log (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    bulk_type          VARCHAR(32)  NOT NULL,               -- default_cards, sets, ...
    source_file_date   DATE         NULL,                   -- Scryfall file generation date
    started_at         TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at       TIMESTAMP    NULL,
    status             VARCHAR(16)  NOT NULL DEFAULT 'RUNNING', -- RUNNING/SUCCESS/FAILED
    printings_upserted INT          NULL,
    faces_upserted     INT          NULL,
    snapshots_written  INT          NULL,
    error_detail       TEXT         NULL,
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- COLLECTION: users
-- password_hash nullable until real auth lands; schema is multi-user from
-- day one so that decision stays open.
-- ---------------------------------------------------------------------------
CREATE TABLE app_user (
    id            UUID          NOT NULL,
    username      VARCHAR(32)   NOT NULL,
    password_hash VARCHAR(100)  NULL,                       -- bcrypt/argon2 later
    created_at    TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uq_user_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- COLLECTION: scan sessions
-- Groups ingest events for batch review/commit. CSV imports and manual
-- entry batches are sessions too — one pipeline, one grouping concept.
-- ---------------------------------------------------------------------------
CREATE TABLE scan_session (
    id           UUID         NOT NULL,
    user_id      UUID         NOT NULL,
    started_at   TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP    NULL,
    device       VARCHAR(64)  NULL,
    PRIMARY KEY (id),
    KEY idx_session_user (user_id),
    CONSTRAINT fk_session_user FOREIGN KEY (user_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- COLLECTION: ingest events (audit + tuning flywheel)
-- raw_read: all OCR'd fields + per-field confidences as captured.
-- corrections: what the normalizer changed (snaps, digit substitutions).
-- confirm_mode USER_PICKED / USER_CORRECTED rows are labeled examples of the
-- pipeline being wrong — the dataset for tuning thresholds later.
-- ---------------------------------------------------------------------------
CREATE TABLE ingest_event (
    id                   UUID          NOT NULL,
    session_id           UUID          NOT NULL,
    source               VARCHAR(16)   NOT NULL,            -- CAMERA / MANUAL / CSV
    raw_read             JSON          NOT NULL,
    corrections          JSON          NULL,
    outcome              VARCHAR(16)   NOT NULL,            -- MATCH / CANDIDATES / NO_MATCH
    resolve_score        DECIMAL(4,3)  NULL,                -- 0.000 - 1.000
    confirm_mode         VARCHAR(16)   NULL,                -- AUTO / USER_PICKED / USER_CORRECTED
    resolved_printing_id UUID          NULL,
    created_at           TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_event_session (session_id),
    KEY idx_event_outcome (outcome, confirm_mode),          -- tuning queries
    CONSTRAINT ck_event_source CHECK (source IN ('CAMERA','MANUAL','CSV')),
    CONSTRAINT fk_event_session  FOREIGN KEY (session_id) REFERENCES scan_session (id),
    CONSTRAINT fk_event_printing FOREIGN KEY (resolved_printing_id) REFERENCES card_printing (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- COLLECTION: copies (row per physical card — no quantity column anywhere;
-- counts are GROUP BY. Each copy keeps its provenance and its acquisition
-- price, denormalized at commit time on purpose: point-in-time value is
-- first-class copy data.)
-- Lifecycle: removed_at instead of DELETE — deleting a copy would silently
-- rewrite valuation history. Active copy = removed_at IS NULL.
-- finish is validated against card_printing.finishes at commit (app-level).
-- ---------------------------------------------------------------------------
CREATE TABLE card_copy (
    id                UUID          NOT NULL,
    user_id           UUID          NOT NULL,
    printing_id       UUID          NOT NULL,
    finish            VARCHAR(16)   NOT NULL DEFAULT 'NONFOIL',
    is_list           BOOLEAN       NOT NULL DEFAULT FALSE, -- drove plst remap at resolve
    card_condition    VARCHAR(8)    NULL,                   -- NM/LP/MP/HP/DMG ('condition' is reserved)
    ingest_event_id   UUID          NULL,                   -- provenance; null for legacy imports
    acquired_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    acquired_price    DECIMAL(12,2) NULL,
    acquired_currency CHAR(3)       NULL,
    acquired_source   VARCHAR(24)   NULL,                   -- SCRYFALL / MANUAL / ...
    removed_at        TIMESTAMP     NULL,
    removed_price     DECIMAL(12,2) NULL,
    PRIMARY KEY (id),
    KEY idx_copy_user_printing (user_id, printing_id),
    KEY idx_copy_user_active (user_id, removed_at),
    CONSTRAINT ck_copy_finish    CHECK (finish IN ('NONFOIL','FOIL','ETCHED')),
    CONSTRAINT ck_copy_condition CHECK (card_condition IS NULL OR card_condition IN ('NM','LP','MP','HP','DMG')),
    CONSTRAINT fk_copy_user     FOREIGN KEY (user_id)         REFERENCES app_user (id),
    CONSTRAINT fk_copy_printing FOREIGN KEY (printing_id)     REFERENCES card_printing (id),
    CONSTRAINT fk_copy_event    FOREIGN KEY (ingest_event_id) REFERENCES ingest_event (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ---------------------------------------------------------------------------
-- COLLECTION: daily valuation rollup (DERIVED data — rebuildable at any time
-- from card_copy + price_snapshot; exists so window/chart queries are range
-- scans instead of 365 as-of joins).
-- Invariant checked nightly:
--   total_value(d) - total_value(d-1) = flow_in + market_change - flow_out
-- Daily attribution terms sum cleanly across any window (7/30/365d).
-- ---------------------------------------------------------------------------
CREATE TABLE collection_valuation (
    user_id           UUID          NOT NULL,
    valuation_date    DATE          NOT NULL,
    currency          CHAR(3)       NOT NULL DEFAULT 'USD',
    total_value       DECIMAL(14,2) NOT NULL,
    active_copy_count INT           NOT NULL,
    flow_in           DECIMAL(14,2) NOT NULL DEFAULT 0,     -- value added by new copies
    flow_out          DECIMAL(14,2) NOT NULL DEFAULT 0,     -- value removed with copies
    market_change     DECIMAL(14,2) NOT NULL DEFAULT 0,     -- price movement on held copies
    PRIMARY KEY (user_id, valuation_date, currency),
    CONSTRAINT fk_valuation_user FOREIGN KEY (user_id) REFERENCES app_user (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
