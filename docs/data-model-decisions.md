# MTG Collection Tracker — Data Model Decisions

Status: accepted (design phase, pre-implementation)
Context: ground-up rewrite of `tkm3d1a/mtg-card-repo`. Camera-based card scanning is the
first-class ingest method; manual entry and CSV import are secondary paths through the
same pipeline. This document records the *decisions and rationale* behind the data model
so the schema can be regenerated for any target database without re-litigating design.

Reference schema artifact: `V1__initial_schema.sql` (written for MariaDB 11.4; see
"Postgres pivot notes" at the end — Postgres is the presumed final target).

---

## 1. Two-sided model: reference vs. collection

**Decision.** The model splits into a *reference side* (`card_set`, `card_printing`,
`card_face`, `price_snapshot`, `bulk_refresh_log`) seeded from Scryfall bulk data, and a
*collection side* (`app_user`, `card_copy`, `scan_session`, `ingest_event`,
`collection_valuation`) owned by users. Sealed product follows the same split (§15).

**Rationale.** The two sides have different lifecycles, backup needs, and write patterns.
Reference data is re-derivable from Scryfall at any time; collection data is not
re-derivable from anywhere.

**Rules that follow.**
- Reference refresh is **upsert-only — never truncate or delete**. Collection rows hold
  FKs into `card_printing`; the Scryfall printing UUID is stable across reseeds, which is
  what makes this safe.
- The seed job never touches collection tables. Collection tables are backed up
  independently.

## 2. Lookup key: (set_code, collector_number, lang)

**Decision.** The unique lookup key for a printing is the normalized triple
`(set_code, collector_number, lang)`, indexed as the hot path.

**Rationale.** Set code + collector number is the only pair readable directly off a
physical card, which makes it the natural key for camera intake (fixed position, fixed
format, OCR-friendly). Scryfall keys printings per-language and the printed info line
includes a language marker, so language is part of the key, not an attribute.

## 3. Faces are always materialized

**Decision.** `card_face` holds 1..n rows per printing — exactly one row for
single-faced cards, one per face for split / adventure / transform / MDFC layouts.
Face rows carry `name`, `type_line`, precomputed `name_norm` / `type_norm`, per-face
images, mana cost, P/T, oracle text.

**Rationale.** The scan verifier compares OCR'd name and type line against candidate
cards. With faces always materialized, the verifier is uniform — iterate faces, score
each, take the best — with zero layout branching. Split cards like `Status // Statue`
(GRN 230) will never OCR as their Scryfall full name; they must match per-face.
Normalization (casefold, strip accents/punctuation, unify dashes) is precomputed at seed
time so scan-time matching is cheap. Images live on faces because the confirm UI shows
per-face art (DFC backs differ from fronts).

## 4. Verifier evidence model: name confirms, type and rarity veto

**Decision.** Resolution confidence combines three signal classes: per-field OCR
confidence, normalization match quality (each correction costs), and cross-checks. The
cross-check fields have **asymmetric evidentiary weight**:
- **Name** is high-entropy → a match is strong confirmation.
- **Type line** and **rarity letter** are low-entropy (thousands of cards share a type
  line) → a match is weak confirmation, but a *mismatch is a strong veto*.

**Rationale.** The dangerous failure is a misread that resolves to a *real but wrong*
card (e.g. "62" read as "82", both exist in the set). Field confidence alone cannot catch
this; the name/type/rarity votes can, nearly for free, because the camera already sees
the whole card.

**Caveats recorded.**
- Type-line verification is a Tier 1/2 signal only. Scryfall's `type_line` is oracle
  text; pre-6th-Edition cards printed "Summon X" / "Interrupt", and printed English type
  lines are not in Scryfall data. The type check is disabled or heavily downweighted for
  old frames to avoid false vetoes.
- Era tiers: **Tier 1** (M15 frame, 2014+) full info line → primary pipeline.
  **Tier 2** (modern frame 2003–2014) number/total but *no set code* → name-primary
  resolve, `/total` acts as a set fingerprint (compare against `card_set.card_count`).
  **Tier 3** (pre-2003) name-only → printings candidate list or manual. Alpha/Beta/
  Unlimited (no set symbol, and pre-1998 no collector number) are out of scope for this
  pipeline (art-hash territory).

## 5. `card_set` is a first-class table

**Decision.** Sets get their own table with `card_count`, `set_type`, `parent_set_code`,
`digital`, `icon_svg_uri`.

**Rationale.** It quietly does four jobs: (1) closed vocabulary for OCR set-code
snapping; (2) `card_count` powers the `/total` fingerprint check; (3) `parent_set_code`
links token sets to parents for the token-collision check (tokens print the parent set's
code but live in separate Scryfall sets with low collector numbers); (4) `digital`
filters Arena-only sets out of candidate generation.

## 6. Legalities as a JSON column, not a format-per-column table

**Decision.** `card_printing.legalities` is JSON.

**Rationale.** Formats churn (WotC adds/retires them); a 21-column table means a
migration per new format. Legality is display/filter data, queried rarely. Accepted
trade-off: mild denormalization (legality is really oracle-level, duplicated across
printings) — noise at personal-collection scale.

## 7. Price model: acquisition on the copy, history on the printing

**Decision.** Two price facts, two homes:
- **Acquisition value** (`acquired_price/currency/source`, plus `acquired_at`) is
  denormalized onto `card_copy` at commit time. First-class, immutable, point-in-time.
- **Market history** lives in `price_snapshot`, keyed by
  `(printing_id, finish, source, currency, captured_date)` — **long format**, one row
  per combination per day. Never a row when a source has no price (absence of row =
  absence of price).

**Rationale.** "What was this copy worth when I added it" is a fact about the copy;
"what is this printing worth over time" is a fact about the printing+finish — the same
market price applies regardless of owner or copy count. Copy-keyed history would store
identical prices N-copies × M-users times daily, and would die or orphan when a copy is
removed. Printing-keyed history survives collection churn and pre-dates ownership
("trend before I bought it").

**Multi-source by construction.** `source` (SCRYFALL / TCGPLAYER / MANUAL / ...) makes
future price feeds additive rows, not schema changes. Scryfall is the default daily feed
(its prices are a once-daily TCGplayer-derived aggregate — fine for trends, imperfect
for spot value). **Never blend sources into one chart series** — same printing, same
day, two sources can legitimately disagree, and the disagreement is information.

**TCGplayer feed (added Dec 2026).** The second source is
[tcgcsv.com](https://tcgcsv.com), a free daily mirror of the TCGplayer catalog and price
API (rebuilt ~20:00 UTC; no key, no sign-up). The TCGplayer API itself and Cardmarket's
API are closed to new developers. Mechanics:
- Join key: `card_printing.tcgplayer_id` / `tcgplayer_etched_id` (V2 migration), filled
  from the same-named Scryfall bulk fields by the reference seed. TCGplayer subtype
  `Normal` → NONFOIL, `Foil` → FOIL; ETCHED uses the separate etched product only (the
  regular product's Foil price is not an etched price).
- Rows: `source = TCGPLAYER`, `currency = USD`, `amount` = market price,
  `captured_date` = the tcgcsv build's UTC date. Owned pairs only, same as Scryfall.
- Runs are `bulk_refresh_log` rows with `bulk_type = tcgcsv_prices` and the build date as
  `source_file_date`; a build with a SUCCESS row is not fetched again.
- Etiquette (tcgcsv FAQ): check `last-updated.txt` first, once a day, spaced requests,
  identifying User-Agent, well under 10k requests/day. A Magic sync is ~1 request per
  TCGplayer group, a few hundred total. No sync at all while nothing owned has an id.
- Scryfall's `usd` is also TCGplayer-derived, so the two series usually agree; the
  TCGplayer series adds etched coverage and a direct productId join. Keep them separate
  per the rule above.
- Not covered: per-condition prices, graded prices, sold comps (paid APIs only). Sealed
  product is priced by the same feed; see §15.

**Refresh mechanics.** The nightly job iterates the *collection* (`SELECT DISTINCT
printing_id, finish FROM card_copy`), not the card universe, and reads prices from the
already-downloaded Scryfall bulk file — zero per-card API calls, zero rate-limit
exposure. On copy commit: ensure a fresh snapshot exists for that printing+finish
(reuse today's or fetch), then stamp its value into the copy's `acquired_*` fields —
one fetch serves both facts.

## 8. Row per physical copy; counts are derived

**Decision.** No quantity column anywhere. Each physical card is a `card_copy` row;
collection counts are `GROUP BY (printing_id, finish)`.

**Rationale.** Per-copy provenance (scan event, confidence, finish, condition,
acquisition price, lifecycle) is the point of the system. A count column cannot carry
per-copy facts; a GROUP BY reproduces the count for free.

## 9. Copy lifecycle: soft removal, never delete

**Decision.** `card_copy.removed_at` (+ optional `removed_price`) instead of row
deletion. Active copy ⇔ `removed_at IS NULL`.

**Rationale.** Valuation-over-time requires historical membership: deleting a copy
silently rewrites last month's collection value. Historical value at time *t* = copies
where `acquired_at ≤ t AND (removed_at IS NULL OR removed_at > t)`. Also enables
realized-gains reporting later.

## 10. Valuation rollup: derived, daily, self-auditing

**Decision.** `collection_valuation` stores one row per user per day per currency:
`total_value`, `active_copy_count`, and the attribution triple
`flow_in` / `flow_out` / `market_change`.

**Rationale.** Window questions (7/30/365-day change, charts) become range scans instead
of repeated as-of joins. The attribution triple separates "value added by new cards" from
"price movement on held cards" — daily terms **sum cleanly across any window**.

**Rules.** This table is *derived* — rebuildable at any time from copies + snapshots; the
base tables remain the single source of truth. The nightly job asserts the
reconciliation invariant `Δtotal = flow_in + market_change − flow_out` and alarms on
violation (catches snapshot gaps and lifecycle bugs for free). Attribution convention:
a newly added copy's `flow_in` contribution is the **market snapshot** value that day
(not `acquired_price`) — buying under market shows up as immediate gain, keeping the
identity exact.

## 11. One ingest pipeline; provenance as the tuning flywheel

**Decision.** All ingest paths (camera, manual, CSV) flow through the same
resolve → confirm → commit pipeline. Manual entry is a degenerate scan
(`source: MANUAL`, implied confidence 1.0). Every ingest attempt writes an
`ingest_event` (raw OCR fields + per-field confidences, normalizer corrections, outcome,
score, `confirm_mode` AUTO / USER_PICKED / USER_CORRECTED), grouped by `scan_session`
(CSV imports are sessions too).

**Rationale.** One pipeline means manual typos get the candidate flow for free, and the
event log is a growing labeled dataset: every USER_PICKED-not-top-candidate and every
USER_CORRECTED is a recorded example of the pipeline being wrong — the data for tuning
thresholds and confusion tables against reality. Resolve is read-only; commit is a
separate batch step so rapid-fire scanning never blocks on confirmation.
Event ↔ copy link is optional both ways (no-match events produce no copy).

## 12. Known identity traps, handled at resolve time

- **The List**: physical cards print the *original* set/number + Planeswalker symbol;
  Scryfall object is set `plst`, compound number `SET-NUM`, different price. `is_list`
  flag drives a remap at resolve; fall back to original printing if the compound key
  misses.
- **Promo stampings**: prerelease/promo-pack cards read identically to regular cards but
  are `{num}s` / `{num}p`. On any successful resolve, check for p/s siblings and surface
  a variant picker at confirm rather than pretending certainty.
- **Tokens**: parent set code + low numbers collide with real cards. Suspiciously low
  `/total` is the tell; check the token set (via `parent_set_code`) first.
- **Finish validation**: `card_copy.finish` (NONFOIL/FOIL/ETCHED enum, not a boolean) is
  validated against `card_printing.finishes` at commit — rejects "foil copy of a card
  never printed in foil". Foil detection stays a manual toggle at confirm; optical foil
  detection is out of scope.
- **Languages**: seed the English `default_cards` bulk file; non-EN resolves fall through
  to on-demand Scryfall fetch (`/cards/{set}/{number}/{lang}`), where `printed_name`
  becomes the name-check target.

## 13. Schema conventions

- Scryfall printing UUID is the `card_printing` PK (stability across reseeds is
  load-bearing). App-generated UUIDs elsewhere.
- `collector_number` stays a raw string; `collector_number_numeric` is derived at seed
  time for set-order sorting.
- Extensible category fields (source, finish, outcome, condition) are VARCHAR with
  app-level enums + light DB CHECKs — not native DB enum types (painful to extend).
- `card_condition`, not `condition` (reserved word in MariaDB/MySQL).
- Everything UTF-8 (utf8mb4 on MariaDB) — card names include accented characters.
- Versioned migrations (Flyway) own DDL; Hibernate `ddl-auto=validate`. The old
  project's `ddl-auto=update` is retired.

## 14. Deliberate omissions (decisions, not oversights)

- No deck / wishlist tables — clean future extension keyed on `oracle_id`.
- No `oracle_card` entity — `oracle_id` column suffices until oracle-level data grows.
- No roles/permissions; auth hardening deferred (schema is multi-user from day one so
  the decision stays open; `password_hash` nullable until auth lands).
- No storage-location/binder tracking on copies (future trivial column).
- No fulltext search index yet.
- No optical foil/condition detection; no art-hash recognition for pre-1998 cards.

---

## 15. Sealed product (added Dec 2026)

**Decision.** Sealed product (booster boxes, packs, bundles, precon decks) is tracked with
the same two-sided shape as cards, in four tables (Flyway V3):
- `tcgplayer_group` — TCGplayer's groups (one per set, plus product/promo groups), with
  `set_code` linked to `card_set` when the abbreviation is a Scryfall set code.
- `sealed_product` — the catalog. App-generated UUID PK; `tcgplayer_product_id` unique as
  the feed's join key; `name_norm` (TextNormalizer) with a trigram index for search; `upc`
  when TCGplayer lists one.
- `sealed_copy` — one row per physical item, like `card_copy`: `acquired_*` on the copy,
  soft removal via `removed_at`. **Opening a box is a removal** (it leaves the collection
  as sealed; its cards come in as card copies).
- `sealed_price_snapshot` — long-format history like `price_snapshot`, minus `finish`.

**Rationale.** Scryfall has no sealed product, so a printing-keyed table cannot hold it, and
bolting a nullable `sealed_product_id` onto `price_snapshot`/`card_copy` would weaken their
NOT NULL FKs and CHECKs for every card row. Separate tables keep each side's invariants
intact; the rules (row per item, acquisition on the copy, history on the product, never
blend sources, upsert-only reference data, soft removal) carry over unchanged.

**Catalog source.** tcgcsv product lists, the same feed that prices them. A product is
sealed when it lists neither `Number` nor `Rarity` in its extended data (every single
lists both). The daily job re-fetches a group's products only when the group's
`modifiedOn` changed since its last fetch (`products_synced_modified_on`), so after the
first full pass it is a handful of extra requests. Catalog rows are never deleted.

**Pricing.** Same daily run as cards, `source = TCGPLAYER`, USD market price, build date.
`Normal` subtype preferred. When only sealed is owned, prices are fetched for the owned
items' groups only.

**Valuation (M3).** `collection_valuation.total_value` covers active card copies and
active sealed copies; the flow/market attribution applies to both the same way. Split
by kind at query time if the UI wants it; no separate rollup columns.

**Not decided yet.** How sealed gets in (search the catalog by name, scan the UPC barcode
with the same camera client, or both); whether a removal records a reason
(opened/sold/traded); MTGJSON as a second sealed catalog (it has contents per product).

---

## Postgres pivot notes

Postgres is the presumed final deployment target. The model is unchanged; the mechanics
improve:

| Concern | MariaDB 11.4 | Postgres |
|---|---|---|
| UUID | native `UUID` (≥10.7 only; else CHAR(36)) | native `uuid`, `gen_random_uuid()` |
| Legalities / raw_read | `JSON` (LONGTEXT + validity check) | `jsonb` — binary, GIN-indexable |
| Fuzzy name matching (Tier 2/3 resolve) | none — app-side Levenshtein over narrowed sets | **`pg_trgm`** extension: `similarity()` + GIN index on `name_norm` = indexed candidate generation. This is the strongest single argument for Postgres in this design. |
| Active-copy queries | composite index incl. `removed_at` | **partial index** `WHERE removed_at IS NULL` |
| `collector_number_numeric` | populated by seed job | `GENERATED ALWAYS AS ... STORED` (or seed job) |
| Charset | must set utf8mb4 explicitly | UTF-8 by default |
| Migrations | Flyway | Flyway (identical workflow) |

Porting `V1__initial_schema.sql`: swap UUID/JSON types per above, drop
charset/engine clauses, add `CREATE EXTENSION IF NOT EXISTS pg_trgm;` and a
`GIN (name_norm gin_trgm_ops)` index on `card_face`, convert
`idx_copy_user_active` to a partial index. Everything else is unchanged.
