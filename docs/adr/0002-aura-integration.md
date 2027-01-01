# ADR 0002: Aura Frame integration through a staging handoff and isolated sidecar

- Status: Accepted
- Date: 2027-01-01
- Refines: [ADR 0001: Immich Frame Curator architecture](0001-architecture.md)
- Vocabulary: [GLOSSARY.md](../../GLOSSARY.md)

## Context

Aura Frames Aspen (1600×1200, 4:3) has no official public upload API and no Java/Quarkus SDK. The only automated upload path is Aura's unofficial app API, which is undocumented, rate-limited, and may change or break without notice. The project still needs an automated path from Immich to a frame while remaining safe to run repeatedly on a NAS and remaining usable if the private API becomes unavailable.

The existing curator scaffold reads Immich metadata only and stages metadata through `FrameSink`. It does not download originals, and its staging output is not the schema the sidecar needs. The end-to-end integration closes that gap: the curator downloads selected originals into batch-scoped staging and writes an atomic manifest v1; a separate one-shot sidecar validates the handoff, prepares images, uploads them through an `UploadPort`, records per-batch results, and cleans up only explicitly tracked assets.

Both applications run as one-shot container jobs orchestrated by a NAS cron wrapper, not as long-running daemons, watchers, or HTTP services. The Aura private API details were validated against a real Aspen in the completed manual spike documented in [the spike results](../spikes/aura-spike-results.md), and the Java Aura adapter has been aligned with the observed request/response shapes and deviations D1-D8. The spike did not observe 401/475/429 error response shapes (T8), so auth-failure and rate-limit behavior remains conservative and based on community observations.

### Relationship to ADR 0001

This decision preserves ADR 0001's core rules: Immich remains the single source of truth; local storage is staging and operational state only; cleanup removes only explicitly tracked `sinkAssetId` values and never scans or bulk-clears a frame; and Aura-specific risk and credentials stay contained in one optional component.

It refines two implementation assumptions in ADR 0001:

- **Aura isolation boundary.** ADR 0001 anticipated future unofficial Aura integration behind the curator's `FrameSink`. That is now split: the curator's `FrameSink` stages a handoff batch and manifest, while the sidecar owns Aura delivery behind its own `UploadPort`. This keeps the risky private API out of the curator process and allows the sidecar to mount staging read-only and run in isolation.
- **Upload confirmation authority.** ADR 0001's `FrameSink.sync` reports uploaded assets directly so the caller can persist them immediately. For Aura, staging no longer marks uploads as confirmed. The sidecar is the sole authority for actual Aura uploads; the curator reconciles confirmed uploads and cooldown timestamps from versioned per-batch sidecar results.

Where this ADR and ADR 0001 differ on the Aura adapter shape, this ADR supersedes ADR 0001; the isolation and cleanup-safety principles remain in force.

## Decisions

### Repository and deployment boundaries

The integration is a Gradle multi-project monorepo with three modules: `curator`, `aura-sync-sidecar`, and a shared `manifest` module that is the single source of truth for the manifest v1 and batch-result contracts. The curator and sidecar are published as separate `linux/amd64` container images (`ghcr.io/schaefer-peter/immich-frame-curator` and `ghcr.io/schaefer-peter/aura-sync-sidecar`), matching the Synology DS720+ target.

### Aura upload strategy and isolation

Aura upload uses the unofficial app API flow: login/session handling, frame selection, `select_asset`, S3 upload with temporary Cognito credentials, `batch_update` metadata, `update_taken_at_date` after upload (so re-uploads with a changed capture date update `taken_at`; request timestamps use the spike-observed microsecond UTC format `yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'`), presentation crop metadata, and `remove_asset` by `asset_local_identifier` for cleanup. S3 uploads use path-style URLs (`https://s3.<region>.amazonaws.com/<bucket>/<key>`) with SigV4 signing over the same canonical URI so dotted buckets such as `images.senseapp.co` do not fail TLS hostname verification; transport failures retain a redacted cause class/detail for diagnosis. If `update_taken_at_date` or `crop.json` fails after `batch_update`, the adapter returns a failed (retryable or permanent) outcome that still carries the known sink asset ID, and the sidecar tracks that asset even though the item failed so a discarded/failed batch can be cleaned up later. Targeted uploads succeed without SQS polling, and cleanup/inventory uses sidecar tracked state rather than the frame's stale `num_assets` counter or an asset-listing scan. All of those details live in a thin `AuraApiUploadAdapter` behind the sidecar's `UploadPort`. Private API shapes, credentials, and endpoint quirks do not leak into the sidecar's domain logic or into the curator.

The sidecar is a Java 21 / Quarkus one-shot application. It reads the current manifest, validates it, prepares Aura-ready images, uploads, writes per-batch results, and exits. There is no long-running daemon, filesystem watcher, or HTTP trigger.

`UploadPort` has three adapters selected explicitly by configuration:

- `AuraApiUploadAdapter` — primary path through the unofficial Aura app API.
- `ManualExportUploadAdapter` — explicit fallback that writes prepared JPEGs and a result file to the export volume for upload through Aura's official web uploader or USB/SD card.
- `DryRunUploadAdapter` — non-mutating adapter for dry-run and tests. It writes marked `dryRun=true` per-batch results for fixture verification without mutating sidecar state or running cleanup; real sidecar runs and the curator ignore dry-run results, so a dry run never consumes a batch.

There is no automatic or silent fallback between adapters. If the selected adapter fails, the failure is surfaced; the operator must deliberately choose the fallback path so partial or ambiguous states are avoided.

### Staging, state, and result handoff contract

The handoff is filesystem-based and has one contract:

- `/staging` is written by the curator and mounted read-only in the sidecar. Each batch uses a batch-scoped directory, with staged originals named from the Immich asset ID plus extension so collisions across batches are impossible; the original filename is manifest metadata only.
- The manifest stays at schema version 1 and is written atomically. It records `batchId`, `sinkId` (`aura`), generation time, `dryRun = false`, seasonal window metadata, `cleanupPolicy` (`replace-tracked` by default, or `none`), and items with `stagedFile`, SHA-256 hash, capture timestamp/date, dimensions, and window metadata. `stagedFile` remains relative with no leading slash and no `..`.
- The shared manifest reader validates schema version, required fields, `sinkId`, SHA-256 hashes, path traversal/relative paths, and refuses manifests marked as dry-run before any upload.
- A writable `/state` volume holds curator state (`/state/curator/state.json`), sidecar state (`/state/sidecar/state.json`, its run lock at `/state/sidecar/run.lock`, and the optional token cache at `/state/sidecar/aura-token.json`), and per-batch results (`/state/results/<batchId>.json`) under separate subdirectories. The sidecar acquires an exclusive OS file lock at `/state/sidecar/run.lock` for each run so overlapping manual/cron runs fail clearly with exit `1` without racing state updates; the OS releases the lock on normal exit or crash. Manual export uses a separate writable `/export` volume.
- Sidecar results are versioned per-batch files, not one mutable global result file. Batch statuses are `success`, `partial`, `failed`, `discarded`; item statuses are `uploaded`, `skipped`, `failed`. Results record `batchId`, sink asset IDs, local identifiers, errors, attempts, timestamps, cleanup outcome (`cleanupStatus` `skipped`/`succeeded`/`failed` plus optional `cleanupError`), and a `dryRun` flag (default `false`; missing cleanup or dry-run fields in older results parse as `skipped`/null/`false`). Dry-run results are ignored by real sidecar runs and the curator for open-batch detection, reconciliation, and staging retention.

Staged files are input only and are never mutated by the sidecar. Per-batch results are the reconciliation and diagnostic surface for both the curator and the operator.

### Idempotency and batch lifecycle

`batchId` drives batch-level idempotency and result lookup. The sidecar skips a `batchId` that was already processed successfully, and retries a partial batch idempotently by skipping already uploaded items while retrying failed or unattempted items.

`local_identifier` is deterministic per photo, derived from the sink ID and Immich asset ID (UUIDv5), so re-uploading the same photo updates the existing Aura asset instead of creating duplicates. `taken_at` is sent explicitly from the manifest's capture timestamp because Aura ignores EXIF dates in uploaded files, and after a successful `batch_update` the adapter calls `update_taken_at_date` (unwrapping the `{"asset": ..., "analytics_optout": ...}` response) because the spike showed re-upload alone does not update an existing asset's `taken_at`.

A missing result for the current manifest, or a result with status `partial` or `failed` (or a dry-run result, which is ignored), is an open batch. The curator refuses to create a new batch while one is open (exit code `3`). `--discard-open-batch` explicitly marks the current batch as `discarded` in curator state and writes or updates its per-batch result to `discarded`, preserving any existing items, so the sidecar exits `0` without re-uploading and stops retrying the abandoned manifest even when no new batch is created. It permits a new batch, including immediately on the same calendar day. The sidecar reads the manifest `batchId` and short-circuits a `discarded` or clean `success` result before staged-file validation so a broken abandoned manifest cannot block scheduled runs. Partial assets remain tracked in sidecar state and are cleaned up when a later batch is accepted. Sidecar state is loaded and validated before uploads and tracked sink IDs are persisted incrementally after each tracked item.

The sidecar uploads sequentially with a small delay and bounded retry/backoff on 429, 5xx, and network errors (defaults: 2 s between assets, at most 3 attempts total with delays of 2 s and 4 s between the reachable attempts; the backoff list is configurable and a third 8 s delay becomes reachable only if the maximum attempts is raised to 4 or more). A permanent item failure stops the batch and writes a partial result rather than hammering the API. Parallel uploads are not used.

### Authentication, secrets, and frame safety

Pre-provisioned `AURA_USER_ID` and `AURA_AUTH_TOKEN` are the primary and default configuration, so no Aura password is required in the container by default. Optional email/password login is opt-in for automatic token renewal and caches the token in the writable state volume. Secrets come from environment variables or container secrets and are never logged. A 401 produces a clear failure instead of a silent retry loop.

An explicit allowlist of frame IDs is mandatory. A missing or non-matching configured frame ID causes refusal; the sidecar never guesses "the only frame" and never targets a shared or family frame by default.

### Image preparation and presentation

The sidecar prepares Aura-ready JPEGs before upload: maximum 2048 px long edge (matching Aura's web uploader), sRGB JPEG, EXIF rotation baked into the pixels, and a 9.5 MB size limit with JPEG quality 90 falling back down to 60 as needed. Full EXIF preservation is not required because Aura ignores EXIF in uploaded files and uses explicit `taken_at`. Decoding uses Java ImageIO plus TwelveMonkeys JPEG/TIFF plugins (JPEG, PNG, GIF, BMP, WBMP, TIFF); other Immich-accepted originals the sidecar cannot decode (HEIC/HEIF including `hif`, WebP, AVIF, JXL, `jp2`, `psd`, `svg`, and all common camera RAW extensions listed in the README) are excluded by curator default so they cannot stall batches, and assets with missing or non-positive dimensions are excluded during selection and skipped defensively during staging.

Landscape photos default to crop and portrait photos default to fit through Aura's visible-area/crop mechanism, configurable per orientation, so portrait photos are not reduced to a narrow central strip on the 4:3 panel. The spike confirmed integer pixel rects in the `"x,y,width,height"` format and full-image fit `0,0,<width>,<height>` (all four `user_*_rect` fields set with `rotation_cw=0`); landscape crop relies on Aura's default landscape crop without a `crop.json` request (spike D5). An explicit centered 4:3 crop rect for non-default portrait `crop` mode is an untested adapter design assumption not exercised by the spike. Rotation is baked into the prepared JPEG rather than relying on `exif_orientation`. V1 uploads without forcing immediate display (`goto`/show-first), leaving the frame's own rotation in control.

### Result reconciliation and staging retention

The curator reads sidecar per-batch results and updates uploaded assets and cooldown timestamps only for confirmed uploads. Merely staging a file does not mark it as uploaded, and failed uploads do not enter cooldown.

Old batch directories are pruned only after a successful result. Staging retention is configurable and defaults to keeping the last successful batch so retries still have their staged files while NAS disk usage stays bounded.

### Cleanup safety and success threshold

Cleanup removes only previously tracked Aura assets that are not part of the accepted current batch. It never scans a frame, never bulk-clears, and never deletes manually added or untracked frame content. A cleanup policy of `none` disables replacement cleanup for that batch.

`cleanup.min-success-ratio` is in `[0, 1]` with default `1.0`; `0` disables cleanup. `successRate = uploaded items / total items`, and the batch acceptance threshold is `ratio == 0 ? 1.0 : ratio`. A batch is closed when `successRate >= acceptanceThreshold`; otherwise it is `partial` and blocks the next curator run until retried. Batch status and exit code follow upload acceptance only: cleanup failure does not downgrade an accepted `success` batch to `partial`. Cleanup runs only when the manifest policy is `replace-tracked`, the adapter performs remote cleanup, `ratio > 0`, and the batch is accepted. Cleanup excludes tracked assets matching either the current batch's sink asset IDs or local identifiers. A permanent per-asset failure continues with later targets; auth, network, and rate-limit failures abort and retry the remaining targets with the configured attempts/backoff. Cleanup outcome is recorded in the batch result (`cleanupStatus`, `cleanupError`) and logged. If cleanup fails, unremoved tracking records are retained so the next sidecar run retries cleanup only for the accepted batch without re-uploading failed or skipped items and updates the result. Operator-readable results, exports, and state files are written `0644` on POSIX filesystems while the token cache stays `0600`.

### Orchestration and exit codes

The NAS cron wrapper runs the sidecar first to retry any open batch, then runs the curator, and runs the sidecar again only when the curator created a new batch. When `--discard-open-batch` is passed, the wrapper skips the pre-run sidecar (so a persistently failing sidecar cannot block recovery) and forwards the flag to the curator, which records the discarded batch/result and permits a new batch.

- Curator: `0` = new batch created, `3` = skipped because a batch is open, `1` = error.
- Sidecar: `0` = success or skipped, `2` = partial, `1` = fatal/config/validation error (including an overlapping run lock).

The wrapper treats exit code `3` as an expected skip, not a failure.

### Verification and testing

A manual spike against the real Aspen using a community Python uploader was completed on 2027-01-01, validating login/token handling, upload, capture date via `taken_at`, idempotent re-upload via `local_identifier`, removal, and crop/fit. Its observed behavior and deviations D1-D8 are recorded in [the spike results](../spikes/aura-spike-results.md) and the Java Aura adapter has been aligned with them. The spike did not capture 401/475/429 error envelopes (T8); conservative retry/backoff and no-retry-on-401 remain based on community observations. See also the [spike runbook](../spikes/aura-spike-runbook.md).

Automated tests use fakes and mocks only: fake `ImmichAssetSource` and `UploadPort`, contract tests between curator-written manifests and the sidecar manifest reader, file-based state/result tests in temporary directories, and thin mocked HTTP/S3 seams inside the Aura adapter. CI never uses live Aura credentials, real frames, live S3, or live Cognito.

## Consequences

- Aura-specific risk, credentials, and private API drift stay contained in one optional sidecar. If Aura integration breaks, the curator and local staging remain usable, and operators can deliberately switch to manual export.
- The shared manifest module and filesystem handoff give one source of truth and enable independent deployment and contract testing of curator and sidecar.
- Upload confirmation becomes asynchronous across processes: the curator cannot assume a staged batch was uploaded. It must verify open-batch state before creating a new batch and reconcile results before updating cooldown, which makes failed or partial batches visible instead of silently abandoned.
- Operators must mount three volumes with correct permissions (`/staging` read-only for the sidecar, `/state` writable, optional `/export`) and run the wrapper in the prescribed order. The explicit one-shot model trades convenience for no daemon and no watcher.
- The conservative success threshold and tracked-only cleanup protect manually added frame content and keep the previous batch intact when a new batch is partial, at the cost of requiring retry or `--discard-open-batch` before curation can proceed.
- The unofficially documented Aura API remains a correctness and availability risk even after the completed spike. The thin adapter and adapter selection limit the blast radius, but error envelopes for 401/475/429 were not observed in the spike, and rate limits, auth token expiry/renewal, and endpoint drift may still force adapter changes.
- Sequential upload, retry/backoff, and image re-encoding add latency and CPU on the NAS, which is acceptable for scheduled one-shot runs.
- Cleanup failures are visible in batch results and logs without making accepted uploads look partial; tracking retained after failure is retried on the next sidecar run.
- Out of scope for this decision: an email-based Aura adapter, long-running sidecar daemon/watcher/HTTP trigger, forced immediate display, browser automation of the Aura web uploader, full EXIF preservation, videos/playlists/multi-frame orchestration beyond the allowlist, native-image or ARM builds, automatic adapter fallback, and live Aura/S3/Cognito tests in CI.
