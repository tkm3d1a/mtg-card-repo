# Cardworks — MTG Collection Tracker

A self-hosted Magic: The Gathering collection tracker where **camera scanning is the main way
cards get in**. Point a phone at a card's collector-info line, resolve it against a local
Scryfall mirror, confirm, done. Manual entry and CSV import go through the same pipeline.

This is a ground-up rewrite of the original `mtg-card-repo` project. The old code is kept
under [`legacy/`](legacy/) for reference only.

## Design docs

Read these before changing the data model or the resolve pipeline:

- [`docs/cardworks-prd-v1.md`](docs/cardworks-prd-v1.md) — product requirements, API surface, milestones
- [`docs/data-model-decisions.md`](docs/data-model-decisions.md) — every data-model decision and its rationale
- [`docs/reference/V1__initial_schema.mariadb.sql`](docs/reference/V1__initial_schema.mariadb.sql) — original MariaDB reference DDL.
  The live schema is the Postgres port in [`server/src/main/resources/db/migration`](server/src/main/resources/db/migration).

## Repository layout

```
server/            Spring Boot 4 modular monolith (Java 25)
  src/main/java/com/tkforgeworks/cardworks/
    reference/     Scryfall mirror (sets, printings, faces, prices, refresh log);
                   reference/tcgcsv: TCGplayer prices + sealed catalog
    ingest/        resolve → confirm → commit pipeline, sessions, ingest events
    collection/    per-copy ownership, browse/search, export
    valuation/     daily valuation rollup, windows, movers
    auth/          accounts, bcrypt, JWT
    common/        shared kernel (enums, text normalization, config properties)
  src/main/resources/db/migration/   Flyway migrations (own the schema)
docs/              PRD + data-model decisions
raw_data/          sample CSVs; opened-cards.csv is the CSV-import test corpus
legacy/            previous implementation (not built)
compose.yaml       app + Postgres for the homelab
```

Modules talk to each other only through public services. Package-level docs
(`package-info.java`) describe what each module owns.

## Running locally

Requirements: JDK 25, Maven 3.9+, Docker (for Testcontainers and Compose).

```bash
# Build and test (the Testcontainers tests are skipped automatically without Docker)
cd server && mvn verify

# Full stack via Docker Compose
cp .env.example .env    # then set DB_PASSWORD and JWT_SECRET
docker compose up -d --build
curl http://localhost:8080/actuator/health
```

To run the app from your IDE against a local database, start only the DB
(`docker compose up -d db` with the `ports` block uncommented) and run
`CardworksApplication`. It defaults to `jdbc:postgresql://localhost:5432/cardworks`.

## Configuration

Everything is set through environment variables:

| Variable | Purpose |
|---|---|
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | Postgres connection |
| `JWT_SECRET` | HS256 signing key for bearer tokens |
| `CARDWORKS_TCGCSV_ENABLED`, `CARDWORKS_TCGCSV_CRON`, `CARDWORKS_TCGCSV_SEALEDCATALOG` | Daily TCGplayer price + sealed catalog sync from tcgcsv.com (on by default, 04:30 daily) |
| `CARDWORKS_*` | Overrides any `cardworks.*` property in `application.yml` (resolve thresholds, refresh cron, Scryfall pacing, …) |

Metrics are served at `/actuator/prometheus` for Grafana/Prometheus scraping.

## Backups

The reference side (sets, printings, faces) can be rebuilt from Scryfall at any time. The
collection side (`app_user`, `card_copy`, `scan_session`, `ingest_event`) **cannot be rebuilt**,
so back up the Postgres volume. For example, with a nightly host cron:

```bash
docker compose exec -T db pg_dump -U cardworks -Fc cardworks > backups/cardworks-$(date +%F).dump
```

## Status

Milestone **M0 (scaffold)** is in place: project layout, module packages, Postgres schema
as Flyway V1, Compose, CI, and Testcontainers wiring. Next up is **M1**: the streaming
Scryfall bulk seed, nightly upsert refresh, and admin trigger. See the milestone list in
the PRD (§13).

Ahead of M3, the **daily TCGplayer sync** from tcgcsv.com is in `reference/tcgcsv`:
- **Sealed catalog** (Flyway V3): booster boxes, bundles, packs and decks into
  `sealed_product`, re-fetching only sets TCGplayer changed. Owned sealed items are
  `sealed_copy` rows; their prices go to `sealed_price_snapshot`.
- **Card prices**: `TCGPLAYER` snapshots for owned cards. These need
  `card_printing.tcgplayer_id` / `tcgplayer_etched_id` (Flyway V2), which the M1 seed must
  fill from Scryfall's fields of the same name; until then no card gets a TCGplayer price.

There are no endpoints for sealed yet; they are listed in the PRD's API table for M3.
