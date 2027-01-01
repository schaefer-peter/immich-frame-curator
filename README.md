# Immich Frame Curator

Minimal Java 21 + Gradle + Quarkus scaffold for a seasonal photo curator that reads metadata from Immich and exports to a pluggable frame sink.

## Requirements

- JDK 21
- Gradle wrapper included (`./gradlew`)

## Commands

```bash
# Run tests
./gradlew test

# Start Quarkus dev mode
./gradlew quarkusDev

# Build
./gradlew build

# Run a single dry-run curation pass
java -jar build/quarkus-app/quarkus-run.jar --dry-run
```

## Contributing

Changes go through pull requests. CI runs the tests and build for every pull request.

## Configuration

| Property | Environment | Default | Purpose |
| --- | --- | --- | --- |
| `immich.base-url` | `IMMICH_BASE_URL` | `http://localhost:2283` | Immich server URL |
| `immich.api-key` | `IMMICH_API_KEY` | unset | Read-only Immich API key (`x-api-key`) |
| `immich.search.max-pages` | `IMMICH_SEARCH_MAX_PAGES` | `100` | Safety cap for Immich metadata search pages |
| `curator.window-days` | `CURATOR_WINDOW_DAYS` | `14` | Seasonal day-of-year window around today |
| `curator.state-file` | `CURATOR_STATE_FILE` | `./data/state.json` | Local JSON state file |
| `curator.timezone` | `CURATOR_TIMEZONE` | `UTC` | Timezone for same-day runs and fallback capture dates |
| `curator.cooldown-days` | `CURATOR_COOLDOWN_DAYS` | `30` | Days before a shown asset is eligible again |
| `curator.dedup-window-minutes` | `CURATOR_DEDUP_WINDOW_MINUTES` | `10` | Burst/series grouping window (anchored at the first shot) |
| `curator.max-per-series` | `CURATOR_MAX_PER_SERIES` | `1` | Assets kept per burst group |
| `curator.batch-size` | `CURATOR_BATCH_SIZE` | `30` | Maximum assets per curation batch |
| `curator.max-per-day` | `CURATOR_MAX_PER_DAY` | `3` | Soft cap per capture day before backfill (`0` disables) |
| `curator.max-per-year` | `CURATOR_MAX_PER_YEAR` | `10` | Soft cap per capture year before backfill (`0` disables) |
| `curator.include-favorites-only` | `CURATOR_INCLUDE_FAVORITES_ONLY` | `false` | Restrict selection to favorites |
| `curator.exclude-videos` | `CURATOR_EXCLUDE_VIDEOS` | `true` | Exclude video assets |
| `curator.exclude-screenshots` | `CURATOR_EXCLUDE_SCREENSHOTS` | `true` | Exclude screenshot assets by filename |
| `curator.excluded-extensions` | `CURATOR_EXCLUDED_EXTENSIONS` | `nef,cr2,cr3,arw,dng,rw2,orf,raf,pef,srw` | Comma-separated filename extensions to exclude |
| `curator.min-width` | `CURATOR_MIN_WIDTH` | `800` | Minimum width filter (portrait-aware, compared against the shorter/longer side) |
| `curator.min-height` | `CURATOR_MIN_HEIGHT` | `600` | Minimum height filter (portrait-aware, compared against the shorter/longer side) |
| `curator.preferred-width` | `CURATOR_PREFERRED_WIDTH` | `1600` | Preferred frame width (Aura Frames Aspen: 1600 px) |
| `curator.preferred-height` | `CURATOR_PREFERRED_HEIGHT` | `1200` | Preferred frame height (Aura Frames Aspen: 1200 px) |
| `curator.dry-run` | `CURATOR_DRY_RUN` | `true` | Default dry-run mode for CLI runs |
| `curator.staging-dir` | `CURATOR_STAGING_DIR` | `./staging` | Local staging directory |

The Immich integration only reads asset metadata from `POST /api/search/metadata`; image binaries are not downloaded. `SeasonalCuratorService.run()` uses the injected clock and configured `FrameSink` in dry-run mode by default. Live syncs record `lastShownAt`, `uploadedAssets`, burst deduplication, cooldown state, and `lastSuccessfulRunDate` in the JSON state file. Batch selection applies soft per-day and per-year caps in score order and backfills remaining slots when fewer diverse candidates are available. A second live run on the same local calendar date is skipped unless explicitly forced with `run(dryRun, true)`.

See [docs/adr/0001-architecture.md](docs/adr/0001-architecture.md) for the architecture decisions.
