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
```

## Contributing

Changes go through pull requests. CI runs the tests and build for every pull request.

## Configuration

| Property | Environment | Default | Purpose |
| --- | --- | --- | --- |
| `immich.base-url` | `IMMICH_BASE_URL` | `http://localhost:2283` | Immich server URL |
| `immich.api-key` | `IMMICH_API_KEY` | unset | Read-only Immich API key (`x-api-key`) |
| `curator.window-days` | `CURATOR_WINDOW_DAYS` | `14` | Seasonal day-of-year window around today |
| `curator.batch-size` | `CURATOR_BATCH_SIZE` | `30` | Maximum assets per curation batch |
| `curator.include-favorites-only` | `CURATOR_INCLUDE_FAVORITES_ONLY` | `false` | Restrict selection to favorites |
| `curator.exclude-videos` | `CURATOR_EXCLUDE_VIDEOS` | `true` | Exclude video assets |
| `curator.min-width` | `CURATOR_MIN_WIDTH` | unset | Optional minimum width filter |
| `curator.min-height` | `CURATOR_MIN_HEIGHT` | unset | Optional minimum height filter |
| `curator.staging.directory` | `STAGING_DIR` | `./staging` | Local staging directory |

The Immich integration only reads asset metadata from `POST /api/search/metadata`; image binaries are not downloaded. `SeasonalCuratorService.run(Instant)` uses the configured `FrameSink` in dry-run mode by default.

See [docs/adr/0001-architecture.md](docs/adr/0001-architecture.md) for the architecture decisions.
