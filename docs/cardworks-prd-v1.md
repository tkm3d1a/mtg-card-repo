# Cardworks — MTG Collection Tracker
## Product Requirements & Design Document (v1)

Status: ready for implementation handoff
Working name: **Cardworks** (placeholder following tkforgeworks naming conventions —
rename freely; alternatives floated: CardForge, Vaultworks)
Predecessor: `tkm3d1a/mtg-card-repo` (ground-up rewrite; no code reuse expected)
Companion artifacts (authoritative for data model — read both before writing code):
- `data-model-decisions.md` — all model decisions + rationale + Postgres pivot notes
- `V1__initial_schema.sql` — reference DDL (MariaDB dialect; **port to Postgres per the
  pivot notes as milestone M0 work**)

---

## 1. Product summary

A self-hosted Magic: The Gathering collection tracker whose **first-class ingest method
is camera scanning**: point a phone at a card's collector-info line, resolve it against a
local Scryfall mirror, confirm, done. Manual entry and CSV import are secondary paths
through the same pipeline. The system tracks per-copy provenance and acquisition value,
maintains daily price history and collection valuation with flow-vs-market attribution,
and exports to common deck-tool CSV formats.

**Core design principle:** set code + collector number (+ language) is the primary key
for physical card identification — it is the only data readable directly off a modern
card, and it is maximally OCR-friendly. Everything else in the resolve pipeline exists
to verify or recover that key.

## 2. Goals and non-goals

### v1 goals
1. Scan-to-collection in under ~3 seconds per card for the auto-confirm path.
2. One ingest pipeline (camera / manual / CSV) with resolve → confirm → commit phases,
   confidence-banded outcomes, and full provenance logging.
3. Local Scryfall reference mirror, bulk-seeded, upsert-refreshed nightly. Zero
   per-card API calls in steady state.
4. Collection views: browse/search owned cards, counts by printing+finish, current value.
5. Valuation: daily snapshots, 7/30/365-day windows, flow-in / flow-out / market-change
   attribution, top movers.
6. Multi-user with simple username/password auth.
7. CSV export (own format + Moxfield-compatible; see `raw_data/example-csv-formats/`
   in the old repo for targets).
8. Deployable via Docker Compose on the homelab.

### Non-goals (v1)
- Optical foil/condition detection; set-symbol recognition (design accommodates later).
- Art-hash recognition for pre-1998 / symbol-less cards (Alpha/Beta/Unlimited out of scope).
- Deck building, wishlists, trades (schema extension points reserved).
- OIDC/Keycloak, roles, email flows (password auth only; schema keeps options open).
- Non-Scryfall price sources beyond the tcgcsv TCGplayer feed (see `data-model-decisions.md`
  §7, "TCGplayer feed"); Card Kingdom, Cardmarket etc. slot in the same way later.
- Public internet exposure hardening (homelab LAN/VPN assumption; don't preclude it).
- iOS polish — Flutter targets both, Android is the tested platform.

## 3. Users

Tim (owner/operator) plus a small number of trusted users (family/friends) on the same
self-hosted instance. Each user has an isolated collection. Registration is open on the
instance (LAN-only assumption); no email verification.

## 4. System architecture

```
┌─────────────────────┐        ┌──────────────────────────────┐
│  Flutter app        │  HTTPS │  Spring Boot modular monolith │
│  (Android-first)    │───────▶│  Java 25                      │
│  - camera + ML Kit  │  JSON  │  modules:                     │
│  - OCR on-device    │        │   reference | ingest |        │
│  - review queue     │        │   collection | valuation |    │
│  - collection views │        │   auth                        │
└─────────────────────┘        └──────────┬───────────────────┘
                                          │ JDBC
                               ┌──────────▼───────────┐   nightly   ┌──────────┐
                               │  PostgreSQL 16+      │◀────────────│ Scryfall │
                               │  + pg_trgm           │  bulk file  │ bulk API │
                               └──────────────────────┘  (download) └──────────┘
```

- **The backend is vision-free.** All OCR happens on-device in the Flutter app; the
  backend receives structured fields + per-field confidences. A future server-side
  recognizer slots behind the same `/resolve` contract.
- **Modular monolith, not microservices.** Enforce module boundaries at the package
  level (Spring Modulith conventions welcome but optional); single deployable jar.
- Scryfall is reached only by the nightly job (bulk download) and the rare on-demand
  fallback fetch (new sets / non-EN cards).

## 5. Tech stack (decided)

| Layer | Choice | Notes |
|---|---|---|
| Backend | Java 25 (LTS), Spring Boot 4.1.x | Spring Framework 7 / Jakarta EE 11; modular monolith; virtual threads fine for the workload. 3.x line is OSS-EOL (June 2026) — do not target it |
| Persistence | Spring Data JPA + native queries where needed | pg_trgm similarity queries are native SQL |
| DB | PostgreSQL 16+ with `pg_trgm` | Port V1 DDL per pivot notes; Flyway owns schema; `ddl-auto=validate` |
| Migrations | Flyway | Versioned from commit one |
| Auth | Spring Security 7.x (ships with Boot 4), bcrypt password hashing, JWT bearer tokens | See §9 |
| Client | Flutter (Android-first) | `google_mlkit_text_recognition`, `camera` |
| JSON | Jackson; **streaming parser for bulk seed** | Never load the bulk file into memory |
| Tests | JUnit 5, Testcontainers (Postgres), golden-file corpus for normalizer/verifier | See §12 |
| Metrics | Micrometer → Prometheus endpoint | Scrapeable by the existing homelab Grafana stack |
| Packaging | Docker image + Compose | See §11 |

Base package: `com.tkforgeworks.cardworks` (adjust to final name).
Module packages: `.reference`, `.ingest`, `.collection`, `.valuation`, `.auth`,
`.common`. Cross-module access through public services only.

**Version alignment note (agent):** target the current Spring Boot 4.1.x patch at
build time and let the Boot BOM drive the tree — Framework 7, Security 7, Hibernate 7,
Jakarta EE 11 namespaces throughout. Any auxiliary dependency (Spring Modulith if used,
Lombok, Testcontainers modules, Flyway) must be a release line that explicitly supports
Boot 4 / Java 25; if one lags, prefer dropping or replacing it over pinning the app
backward. Do not introduce Boot 3.x-era guides/snippets that reference `javax.*` or
removed Boot 3 auto-configuration APIs.

## 6. Data model

Authoritative in the companion artifacts. Implementation notes for the agent:

- **M0 task:** port `V1__initial_schema.sql` to Postgres exactly as specified in the
  pivot-notes table of `data-model-decisions.md` (uuid/jsonb types, `CREATE EXTENSION
  pg_trgm`, GIN trigram index on `card_face.name_norm`, partial index on active copies).
- Reference refresh is **upsert-only**; never delete/truncate reference rows.
- No quantity columns anywhere — counts are `GROUP BY`.
- `card_copy` deletion is forbidden; removal = set `removed_at`.
- Enums (source, finish, outcome, confirm_mode, condition) live in Java; DB stores
  VARCHAR with light CHECKs.

## 7. Core behavior specifications

### 7.1 Normalization (module: ingest)

Input: raw OCR fields `{set, number, name, typeLine, rarityLetter, total, lang}` +
per-field confidences (0–1; manual/CSV paths imply 1.0 and may omit name/type).

Rules (apply in order; log every applied correction into `ingest_event.corrections`):
1. Set: casefold, trim. If not in `card_set` vocabulary → edit-distance-1 snap using a
   letter confusion table (O↔0, I↔1↔l, B↔8, S↔5, G↔6, Z↔2, D↔O), cost-weighted.
   One valid neighbor → snap with score penalty; multiple → branch candidates.
2. Number: strip leading zeros; split `/total` (retain total); whitelist trailing
   suffixes {a–e, p, s, ★, †}; non-whitelisted trailing chars stripped with penalty.
3. Digit-confusion substitutions (0↔8, 1↔7, 6↔8, 3↔8, 5↔6) generated **only** on lookup
   miss or low field confidence; ≤2 substitutions; substituted resolves can never
   auto-confirm (candidates band ceiling).
4. Name/type normalization for matching: casefold, strip accents + punctuation, unify
   dashes/whitespace (must mirror the seed-time `_norm` computation — share the code).
5. `is_list` flag → remap to set `plst`, number `{SET}-{NUM}`; fall back if missing.

### 7.2 Resolve + verifier (module: ingest)

1. Primary lookup: `(set, number, lang)` unique index.
2. Verifier on any candidate printing — iterate its `card_face` rows, score best face:
   - **name similarity** (trigram/Levenshtein ratio vs `name_norm`) — *confirming*
     evidence (high entropy).
   - **type similarity** vs `type_norm` and **rarity letter** vs `rarity` — *veto*
     evidence: match adds little, mismatch subtracts heavily (low entropy).
   - `/total` vs `card_set.card_count` sanity check.
   - Era-tier rule: type-line check disabled/downweighted for pre-M15 frames
     (oracle vs printed divergence).
3. Composite score = f(field confidences, normalization penalties, verifier votes).
   Exact weights are v1 constants in config — expect tuning; do not hardcode.
4. Bands (config: `cardworks.resolve.auto-confirm-min`, `.candidate-min`, defaults
   0.90 / 0.50 to start):
   - ≥ auto-confirm-min AND no veto AND no substitutions → `MATCH`
   - ≥ candidate-min or any fuzzy path → `CANDIDATES` (ranked, ≤8, with face images)
   - else → `NO_MATCH`
5. Tier-2 strategy (no set code readable): name-primary — pg_trgm top-k on `name_norm`,
   filter/rank by number match and `/total`≈`card_count` fingerprint; always lands in
   CANDIDATES at best.
6. On-demand Scryfall fallback (miss + high-confidence fields, e.g. set newer than
   seed; or non-EN lang not seeded): fetch `/cards/{set}/{number}/{lang}`, upsert into
   reference, re-run verifier (use `printed_name` as name target for non-EN).
   Respect 100ms spacing + 429 backoff.
7. Resolve **persists the `ingest_event`** (audit) but never mutates collection state.
8. Token guard: if `/total` ≤ 30 and a token sibling set exists via `parent_set_code`,
   check token set and include token printing in candidates.
9. Promo siblings: on MATCH, if `{num}s`/`{num}p` printings exist, response includes
   them as `variants` for the confirm UI.

### 7.3 Sessions, confirm, commit (module: ingest)

- `scan_session` groups events (camera sessions, CSV imports, manual batches alike).
- Client behavior: MATCH results stage locally with a glance-confirm card (image +
  name); CANDIDATES/NO_MATCH queue for review; user finalizes the session → one batch
  commit call.
- Commit, per event: validate finish against `card_printing.finishes` (reject
  impossible foils), create `card_copy` (linking `ingest_event_id`), set event
  `confirm_mode` (AUTO / USER_PICKED / USER_CORRECTED), stamp `acquired_*` from the
  freshest same-day price snapshot for (printing, finish) — fetching one if absent
  (§7.5). Batch is transactional per event, not all-or-nothing: report per-event
  success/failure.
- CSV import: multipart upload → parsed rows become MANUAL-confidence events in a new
  session → same resolve/commit path. **Migration + fixture:** the old repo's
  `raw_data/opened-cards.csv` (columns `collectorNumber,setID,isFoil,isList,language`)
  must import successfully; it doubles as the integration-test corpus.

### 7.4 Collection & valuation (modules: collection, valuation)

- Browse/search owned cards: filter by set, name (pg_trgm), color identity, finish,
  rarity; group by printing+finish with counts; per-copy drill-down shows provenance.
- Current value: latest snapshot per owned (printing, finish) × copy counts, plus latest
  sealed snapshot per owned sealed product × copy counts.
- Sealed product (boxes, packs, bundles, decks): browse/search the catalog
  (`sealed_product`, pg_trgm on `name_norm`, UPC lookup), add/remove sealed copies,
  include them in value, windows and movers. See `data-model-decisions.md` §15.
- Valuation windows: read `collection_valuation` range scans; expose 7/30/365d change
  and the flow_in/flow_out/market_change attribution per window (daily terms sum).
- Top movers: price delta over window per owned (printing, finish), both absolute and
  percentage rankings, portfolio impact = delta × copy count.
- Copy removal endpoint sets `removed_at` (+ optional `removed_price`).

### 7.5 Nightly refresh job (module: reference + valuation)

Detailed design intentionally deferred; v1 implements this contract:
1. Download Scryfall `default_cards` bulk file (stream to disk; never into heap) +
   `/sets` listing. Record run in `bulk_refresh_log`.
2. Stream-parse; upsert `card_set`, `card_printing`, `card_face` (skip unchanged via
   `scryfall_updated_at`; recompute `_norm` and `collector_number_numeric` on write).
3. Extract prices **only for owned (printing, finish) pairs** → append
   `price_snapshot` rows (long format; no row when no price).
4. Compute per-user `collection_valuation` for the day; **assert the reconciliation
   invariant** `Δtotal = flow_in + market_change − flow_out`; log/alert on violation.
5. Idempotent per day (unique keys make re-runs safe); resumable ordering
   (sets → printings → faces → prices → valuation); failures leave a FAILED log row
   and do not corrupt prior state.
Also expose manual trigger + status (admin endpoints, §8).

## 8. API surface (v1)

All under `/api`, JSON, JWT bearer auth except `auth/*` and `/actuator/health`.

| Method & path | Purpose |
|---|---|
| POST `/auth/register` | username+password → account (409 on taken name) |
| POST `/auth/login` | → `{ token, expiresAt }` |
| POST `/ingest/sessions` | open session `{source-hint, device}` → id |
| POST `/ingest/resolve` | body per contract below → MATCH / CANDIDATES / NO_MATCH; writes ingest_event |
| POST `/ingest/sessions/{id}/commit` | batch `[ {eventId, printingId, finish, isList, condition?} ]` → per-event results |
| POST `/ingest/import/csv` | multipart file → session id + resolve summary |
| GET `/collection` | filters + paging → grouped holdings |
| GET `/collection/copies?printingId=` | per-copy detail incl. provenance |
| DELETE `/collection/copies/{id}` | soft-remove (`removed_at`, optional `removedPrice`) |
| GET `/collection/summary` | totals, counts, current value |
| GET `/collection/valuation?window=7d|30d|365d` | series + attribution |
| GET `/collection/movers?window=&rank=abs|pct` | top movers |
| GET `/collection/export?format=cardworks|moxfield` | CSV download |
| GET `/reference/sealed?q=&upc=` | search the sealed catalog |
| GET `/collection/sealed` | owned sealed items, grouped by product, with current value |
| POST `/collection/sealed` | add sealed copies `{sealedProductId, count, acquiredPrice?}` |
| DELETE `/collection/sealed/{id}` | soft-remove (opened/sold), optional `removedPrice` |
| GET `/reference/printings/{set}/{number}?lang=` | printing + faces (confirm UI data) |
| GET `/reference/search?name=&set=` | trigram name search |
| POST `/admin/refresh` / GET `/admin/refresh/status` | trigger + inspect nightly job |

Resolve request/response (canonical from design discussion):
```json
POST /api/ingest/resolve
{ "sessionId": "…", "source": "CAMERA",
  "raw": { "set": "DMU", "number": "0262", "name": "Sheoldred",
           "typeLine": "Legendary Creature - Phyrexian Praetor",
           "rarityLetter": "M", "total": "0281", "lang": "en" },
  "fieldConfidence": { "set": 0.97, "number": 0.88, "name": 0.91, "typeLine": 0.86 } }

→ { "eventId": "…", "status": "MATCH",
    "card": { "printingId": "…", "name": "…", "setCode": "…", "collectorNumber": "…",
              "imageUriSmall": "…", "finishes": ["NONFOIL","FOIL"] },
    "score": 0.95, "variants": [ …promo siblings if any… ] }
→ { "eventId": "…", "status": "CANDIDATES", "candidates": [ { "card": …, "score": … } ] }
→ { "eventId": "…", "status": "NO_MATCH", "normalized": { … } }
```

## 9. Auth (v1 scope)

- Spring Security; bcrypt (strength ≥ 10) into `app_user.password_hash`.
- Stateless JWT bearer (HS256, secret from env; 24h expiry; no refresh tokens in v1 —
  re-login is acceptable for a homelab app).
- All collection/ingest data strictly scoped by authenticated user id; no cross-user
  reads. No roles. Rate-limit login attempts (simple in-memory bucket is fine).
- Out of scope: password reset, email, OIDC (keep `password_hash` semantics compatible
  with a future migration).

## 10. Non-functional requirements

- **Resolve latency:** p95 < 300ms on homelab hardware for indexed-path resolves
  (scan UX depends on it). Trigram fallback p95 < 1s.
- **Seed/refresh:** full initial seed of default_cards (~100k printings, 400MB+ JSON)
  completes on homelab hardware with bounded memory (streaming parse, batched upserts
  ~500–1000 rows/batch). No 100MB-style file-size walls — nothing buffers whole files.
- **Config over constants:** score weights, band thresholds, confusion tables, cron
  schedule, Scryfall pacing all in `application.yml` under `cardworks.*`.
- **Observability:** Micrometer counters/timers for resolve outcomes by band, verifier
  vetoes, refresh durations, snapshot counts; Prometheus endpoint enabled.
- **Backups:** Postgres volume + documented `pg_dump` cron guidance in the README
  (collection side is the irreplaceable data).
- **Logging:** structured; every applied normalization correction and every band
  decision traceable via `ingest_event`.

## 11. Deployment (Docker Compose, homelab)

- Two services: `app` (Temurin 25 JRE image, non-root) and `postgres:16` with named
  volume; healthchecks on both; app waits for db healthy.
- All secrets/config via environment (`DB_URL`, `DB_USER`, `DB_PASSWORD`,
  `JWT_SECRET`, `CARDWORKS_*` overrides).
- Nightly job runs in-app via Spring scheduling (no external cron dependency);
  schedule configurable.
- Image build should slot into the existing homelab CI/CD pipeline (standard
  Dockerfile, no exotic build steps).

## 12. Testing strategy (agent: treat as definition-of-done input)

1. **Normalizer/verifier golden corpus** — a checked-in table of raw-OCR → expected
   outcome cases covering: clean Tier-1 reads, each confusion substitution, set-code
   snap, split/adventure/DFC face matching (incl. Status // Statue), List remap, promo
   siblings, token collision, Tier-2 name-primary, veto cases (wrong-but-real card).
   Pure unit tests; this corpus is the pipeline's spec.
2. **Testcontainers integration** — Postgres with pg_trgm; full resolve→commit flow;
   upsert-refresh idempotency; valuation invariant holds across add/remove/price-move
   scenarios.
3. **CSV migration test** — old `opened-cards.csv` imports end-to-end.
4. **Contract tests** for the API surface in §8 (the Flutter client codes against them).
5. Seed pipeline memory test: parse a multi-hundred-MB fixture without heap growth
   (can be a sliced real bulk file).

## 13. Milestones (build order)

- **M0 — Scaffold:** repo layout, Spring Boot skeleton with module packages, Postgres
  port of V1 schema as Flyway migrations, Compose file, CI build, Testcontainers wiring.
- **M1 — Reference mirror:** streaming bulk seed + nightly upsert refresh +
  `bulk_refresh_log` + admin trigger/status. Acceptance: full seed on homelab within
  memory bounds; re-run is a fast no-op.
- **M2 — Ingest pipeline:** normalization, resolve, verifier, sessions, commit, manual
  + CSV paths, golden corpus green. Acceptance: `opened-cards.csv` imports; resolve
  contract stable.
- **M3 — Collection + prices + valuation:** browse/search, snapshots for owned pairs,
  sealed product endpoints (catalog and pricing already built in `reference/tcgcsv`),
  acquisition stamping, valuation rollup + invariant, windows + movers, export.
- **M4 — Flutter client:** login, scan screen (ML Kit field extraction for the
  info-line + title + type-line crops), staged auto-confirms, review queue, session
  commit, collection + value dashboard. Android-tested.
- **M5 — Hardening:** metrics dashboards, backup docs, threshold tuning pass using
  accumulated `ingest_event` data, README.

Backend milestones M0–M3 are client-independent; the client can be built against §8
contracts + fixtures from M2 onward.

## 14. Open questions / deferred designs

- Nightly job detailed design (ordering/failure handling beyond §7.5 contract) — design
  session pending.
- Verifier scoring function exact weights — start with config defaults, tune from
  `ingest_event` data.
- Set-symbol classifier (Tier 2/3 enabler; Keyrune vectors as reference set) — future.
- Third price source integration; realized-gains reporting; decks/wishlists; storage
  locations; OIDC. All have reserved extension points per `data-model-decisions.md` §14.
