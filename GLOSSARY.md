# Glossary

Canonical domain vocabulary for this repository. Use these terms consistently in issues, ADRs, tests, and code; see [docs/agents/domain.md](docs/agents/domain.md) for the single-context documentation layout, [ADR 0001](docs/adr/0001-architecture.md) for the core architecture, and [ADR 0002](docs/adr/0002-aura-integration.md) for the Aura integration.

Definitions are domain-level. Implementation details and architectural trade-offs live in the ADRs.

## Curation

- **Immich library** — The user's photo library owned by Immich. Immich is the single source of truth for photo metadata, originals, albums, and deletions; the curator only reads from it and never edits or deletes Immich data.
- **Immich asset** — A photo or video record in Immich. The curator selects assets from the library and refers to them by their Immich asset ID. Prefer "Immich asset" over "photo" when identity or metadata matters.
- **ImmichAssetSource** — Read-only boundary through which the curator fetches Immich asset metadata and image originals. Avoid "Immich client" when naming the domain boundary.
- **Supported original formats** — Image formats the sidecar can decode with Java ImageIO plus its JPEG/TIFF plugins: JPEG (`jpg`, `jpeg`, `jpe`, `jfif`, `insp`, `mpo`), PNG, GIF, BMP, WBMP, and TIFF (`tif`, `tiff`). Other Immich-accepted formats the sidecar cannot prepare—HEIC/HEIF (`heic`, `heif`, `hif`), WebP, AVIF, JXL, JPEG 2000 (`jp2`), Photoshop (`psd`), SVG, and camera RAW formats (`nef`, `cr2`, `cr3`, `arw`, `dng`, `rw2`, `orf`, `raf`, `pef`, `srw`, `3fr`, `ari`, `cap`, `cin`, `crw`, `dcr`, `erf`, `fff`, `iiq`, `k25`, `kdc`, `mrw`, `nrw`, `ori`, `raw`, `rwl`, `sr2`, `srf`, `x3f`)—are excluded by curator default (`CURATOR_EXCLUDED_EXTENSIONS`); assets with missing or non-positive dimensions are excluded during selection and skipped defensively during staging.
- **Capture date** — The calendar date on which a photo was taken, used for seasonal matching, batch diversity, and deduplication. It is derived from Immich capture metadata, falling back to the configured timezone when only an instant is available.
- **Capture timestamp** — The capture instant for a photo, carried through the handoff and sent explicitly to Aura as `taken_at`. Aura ignores EXIF in uploaded files, so this field—not file metadata—determines the displayed date.
- **Seasonal window** — The configured number of days before and after the reference date (today in the configured timezone) within which a photo's capture day-of-year qualifies as seasonal. The manifest records the reference date and the before/after window lengths.
- **Seasonal curation** — Selecting photos whose capture day-of-year falls within the seasonal window around today, matching the time of year across years rather than a contiguous calendar date range.
- **Series (burst)** — A group of photos captured close together in time, anchored at the first shot and bounded by the deduplication window. A photo with a date-only capture time is treated as its own series.
- **Deduplication** — Grouping candidates into series and keeping at most the configured maximum per series, preferring favorites, higher resolution, and score. Prefer "deduplication" and "series" over "duplicate removal" for this process.
- **Batch balance** — Applying soft caps on how many selected photos may share a capture day or capture year, then backfilling remaining slots from capped candidates in rank order so a batch stays diverse without shrinking below its target size.
- **Cooldown** — The period after a photo's upload is confirmed during which that photo is excluded from selection. Only confirmed uploads start or extend cooldown; failed uploads do not. Cooldown is tracked with a last-shown timestamp per Immich asset.
- **Curation run** — One execution of the curator: fetch candidates, filter/score by season, deduplicate, apply cooldown, balance the batch, hand it to a frame sink, and reconcile confirmed results. A second live run on the same local calendar date is skipped unless explicitly forced.

## Batch and handoff

- **FrameSink** — The curator's output boundary to a frame destination. A sink receives a FrameBatch, must make no files or remote changes during a dry run, and may clean up only explicitly supplied tracked asset IDs—never by scanning a target or bulk-clearing. For Aura, staging stages a batch and manifest while the sidecar confirms actual uploads.
- **FrameBatch** — An immutable unit of selected assets (with creation time) passed from the curator to a FrameSink for one curation batch.
- **Frame asset (FrameAsset)** — A selected Immich asset within a FrameBatch, retaining its Immich asset ID plus the filename and capture time needed for staging and handoff.
- **Batch (curation batch)** — The set of selected Immich assets produced by one curation run and tracked as one unit through staging, upload, results, and cleanup. Prefer "batch" over "job" for this unit; a curation run is the process that creates it.
- **Batch ID (`batchId`)** — The stable identifier for one curation batch, shared across the manifest, staging directory, sidecar results, and curator state. It is also the batch-level idempotency key.
- **Manifest (manifest v1)** — The atomic, versioned handoff document describing exactly one batch: schema version, batch ID, sink ID, generation time, dry-run flag, seasonal window, cleanup policy, and items with relative staged-file paths, checksums, capture metadata, and dimensions. It is the single source of truth for the handoff contract and is shared by curator and sidecar. A manifest marked as dry-run is refused by the sidecar.
- **Handoff contract** — The closed contract between curator and sidecar: staged files plus manifest v1 as input, and versioned per-batch results as output.
- **Staging directory (staging volume)** — The batch-scoped input area where the curator writes staged originals and the manifest. It is mounted read-only in the sidecar, is never a photo library or source of truth, and is only pruned under staging retention.
- **Staged file (`stagedFile`)** — A relative path within staging pointing to a downloaded original for a manifest item. It has no leading slash and no `..`, uses batch-scoped sanitized names rather than the original filename, and must not escape staging.
- **Staging retention** — The configurable policy for pruning old batch directories. It defaults to keeping the last successful batch and prunes only after a successful result so retries retain their staged files.
- **Sink ID (`sinkId`)** — The identifier of the frame destination. The Aura handoff manifest requires `aura`.
- **Dry run** — An execution mode that changes no production files, state, or remote resources and performs no upload confirmation callbacks. In Aura delivery, the sidecar refuses manifests marked as dry-run. The sidecar's dry-run adapter simulates uploads and writes a marked `dryRun=true` per-batch result for verification without mutating sidecar state, running cleanup, or overwriting an existing production result; real sidecar runs and the curator ignore dry-run results so a dry run never consumes a batch.

## Sidecar and Aura delivery

- **Sidecar** — The optional, one-shot process that validates the current manifest, prepares images, uploads a batch through an upload adapter, writes a per-batch result, and exits. It is not a daemon, watcher, or HTTP service.
- **UploadPort** — The sidecar's output boundary for delivering prepared batch items to a destination. Domain logic depends only on this boundary; Aura private API details remain behind it.
- **Upload adapter** — A replaceable implementation of `UploadPort`. The canonical adapters are:
  - **Aura API adapter** — Primary adapter using Aura's unofficial app API.
  - **Manual export adapter** — Explicit fallback that writes prepared JPEGs and a result file to the export volume for upload through Aura's official web uploader or USB/SD card. It has no `sinkAssetId`s, does not run remote cleanup, and does not apply cooldown.
  - **Dry-run adapter** — Non-mutating adapter used for dry-run and tests. Its results are marked `dryRun=true` and ignored by the curator and real sidecar runs.
- **Adapter selection** — Explicit operator configuration choosing one upload adapter. There is no silent or automatic fallback between adapters; failure of the selected adapter is surfaced.
- **Aura API** — Aura's unofficial app API (login/session, frame selection, asset selection, temporary-credential S3 upload, batch metadata update, removal). It is undocumented, rate-limited, and may change; it is isolated inside the Aura API adapter.
- **Frame allowlist** — The explicit set of Aura frame IDs the sidecar may target. A missing or non-matching configured frame ID is a refusal; the sidecar never guesses "the only frame" and never targets shared or family frames by default.
- **Prepared image** — An image transformed to Aura-compatible upload constraints: sRGB JPEG, maximum 2048 px long edge, EXIF rotation baked into pixels, and at most 9.5 MB. Compression quality may be lowered as needed to meet the size limit.
- **Crop/fit presentation** — Per-orientation framing of prepared images on the Aura 4:3 panel: landscape defaults to crop and portrait defaults to fit through Aura's visible-area/crop mechanism, configurable per orientation, using spike-confirmed integer pixel `"x,y,width,height"` rects in the four `user_*_rect` fields with `rotation_cw=0`. V1 does not force immediate display.
- **Local identifier (`local_identifier`)** — The deterministic per-photo identifier derived from the sink ID and Immich asset ID (UUIDv5). Sending the same `local_identifier` again updates the existing Aura asset instead of creating a duplicate, making it the per-photo idempotency key.
- **Sink asset ID (`sinkAssetId`)** — Aura's identifier for an uploaded asset, recorded in sidecar state and batch results and used by the curator for reconciliation and safe cleanup. Prefer "sink asset ID" over "remote asset ID".
- **Pre-provisioned credentials** — The primary Aura authentication mode: an existing user ID and auth token supplied through environment variables or container secrets. Optional email/password login is opt-in for token renewal; secrets are never logged, and an unauthorized response produces a clear failure rather than a retry loop.
- **Export volume** — The writable area where the manual export adapter writes prepared images and a result file. It is separate from staging and operational state.

## Results, tracking, and cleanup

- **Batch result (per-batch result)** — The versioned sidecar record for one batch, containing batch and item statuses, sink asset IDs, local identifiers, errors, attempts, timestamps, cleanup outcome (`cleanupStatus` and optional `cleanupError`), and a `dryRun` flag (default `false`). Results are stored per batch at `/state/results/<batchId>.json`, not as one mutable global file, and are used by the curator for reconciliation and by the operator for diagnosis. Older results without cleanup or dry-run fields are read as cleanup `skipped`/null and `dryRun=false`; results with `dryRun=true` are ignored by real sidecar runs and by the curator.
- **Batch status** — One of `success`, `partial`, `failed`, or `discarded`, describing a batch's upload outcome. `success` is based on upload acceptance against the success threshold and is not downgraded to `partial` solely because cleanup failed; cleanup outcome is recorded separately in the batch result.
- **Item status** — One of `uploaded`, `skipped`, or `failed`, describing an individual asset's outcome within a batch.
- **Confirmed upload** — An item whose batch result records it as uploaded with a sink asset ID. Only confirmed uploads update uploaded asset records and cooldown timestamps; staging alone is not confirmation.
- **Reconciliation** — The curator's reading of sidecar batch results to update uploaded assets and cooldown only for confirmed uploads. The sidecar result, not the staging action, is the authority for whether an upload happened.
- **Open batch** — A batch whose result is missing, is marked `partial` or `failed`, or has a dry-run result (dry-run results are ignored for lifecycle decisions). An open batch blocks the curator from creating a new batch until the sidecar completes it or the operator explicitly discards it.
- **Accepted batch** — A batch whose success rate meets the acceptance threshold, making it closed. Only an accepted batch serves as the current frame content for cleanup purposes.
- **Discarded batch** — A batch explicitly abandoned through the operator escape hatch, marked `discarded` in curator state and written or updated as a `discarded` batch result (preserving existing items) so the sidecar skips it without re-uploading—short-circuiting before staged-file validation—and a new batch can be created immediately, even on the same day and when curation creates no new manifest. Partial assets remain tracked and are cleaned up when a later batch is accepted.
- **Success rate** — Uploaded items divided by total items in the batch.
- **Success threshold (`cleanup.min-success-ratio`)** — The configured ratio in `[0, 1]`, default `1.0`, governing cleanup and batch acceptance. A value of `0` disables cleanup, and the acceptance threshold treats `0` as `1.0`. Cleanup runs only when the threshold is greater than `0`, the batch is accepted, and the success rate meets the threshold.
- **Cleanup** — Removing previously tracked Aura assets that are not part of an accepted current batch (excluding targets matching either the current batch's sink asset IDs or local identifiers), sending each tracked asset's `local_identifier` to Aura's `remove_asset` while keying cleanup outcomes and state retention by `sinkAssetId`. Cleanup never scans a frame, never bulk-clears, and never removes untracked or manually added content. Permanent per-asset failures do not stop later targets; auth, network, and rate-limit failures abort and retry the remaining targets with the configured attempt/backoff settings, and removals are paced with the configured delay between assets. A cleanup failure is recorded in the batch result (`cleanupStatus=failed`, `cleanupError`) and logged without changing an accepted batch's status or exit code; unremoved tracking records are retained so the next sidecar run retries cleanup only—without re-uploading failed or skipped items—and updates the result.
- **Cleanup policy (`cleanupPolicy`)** — The manifest's instruction for handling previously tracked assets after the batch: `replace-tracked` (default) or `none`. The curator selects it through `CURATOR_CLEANUP_POLICY` (`curator.cleanup-policy`).
- **Tracked asset** — An asset previously uploaded through the sidecar and recorded in sidecar state. Only tracked assets are eligible for cleanup; untracked frame content is never removed.
- **Uploaded asset** — Curator state record linking a confirmed upload's Immich asset ID, sink ID, sink asset ID, batch ID, and upload time. Records are append-only and scoped by sink, so re-uploads retain prior sink IDs.
- **Pending upload** — Curator state record for an in-flight sync that may need reconciliation after an interruption. Pending uploads are checked against the sink before new selection.
- **Curator state** — Operational state persisted outside Immich: uploaded assets, pending uploads, last-shown/cooldown timestamps, last successful run date, and batch lifecycle markers such as open/discarded batches. It is not a photo library.

## Preferred wording

- Use **batch** for the unit of selected assets moved through the handoff; use **curation run** for the process that creates it.
- Use **sink asset ID** (`sinkAssetId`) rather than "remote asset ID" or "frame asset ID".
- Use **local identifier** (`local_identifier`) rather than "upload key" for the deterministic Aura idempotency identifier.
- Use **tracked asset** rather than "owned asset"; untracked frame content is never eligible for cleanup.
- Use **open batch** and **discarded batch** rather than "stuck job" or "cancelled batch".
- Use **accepted batch** for a batch closed at or above the acceptance threshold; a batch below the threshold is **partial** and blocks the next curation run.
- Use **upload adapter** rather than "Aura client" for a `UploadPort` implementation, and **sidecar** rather than "sync daemon".
