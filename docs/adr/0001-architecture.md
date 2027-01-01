# ADR 0001: Immich Frame Curator architecture

- Status: Accepted
- Date: 2026-12-22
- Refined by: [ADR 0002: Aura Frame integration through a staging handoff and isolated sidecar](0002-aura-integration.md) (Aura delivery moves behind the sidecar's `UploadPort`; isolation intent unchanged)

## Context

The curator selects seasonal photos from an Immich library and exports them to a frame target. It must remain safe to run repeatedly and must not become a second photo library.

## Decisions

### Immich is the single source of truth

Immich owns photo metadata, originals, albums, and deletions. The curator only reads from Immich through the `ImmichAssetSource` port. Local storage is limited to staging output and operational state; it never replaces or edits Immich data.

### Pluggable `FrameSink` port

All frame destinations are hidden behind `FrameSink`:

- `sync(FrameBatch batch, boolean dryRun, Consumer<FrameUpload> onUploaded)` exports a batch and reports each uploaded asset through `onUploaded` so the caller can persist it immediately. With `dryRun = true`, no files or remote state may be changed and `onUploaded` must not be invoked.
- `findSinkAssetId(String immichAssetId)` is a read-only lookup used to reconcile interrupted uploads recorded as pending.
- `cleanup(Set<String> trackedAssetIds, boolean dryRun)` removes only explicitly supplied asset IDs. A sink must never scan a target and delete everything it finds, and must never perform a bulk clear.

`LocalStagingSink` is the working baseline. It writes selected asset metadata and `manifest.json` to a configurable staging directory. `NoopAuraFrameSink` is a placeholder that performs no network calls.

### Local state tracks self-uploaded IDs for safe cleanup

Local state persists `uploadedAssets` records (`immichAssetId`, `sinkId`, `sinkAssetId`, `batchId`, `uploadedAt`) together with `lastShownAt` timestamps for cooldown and `pendingUploads` for in-flight syncs. Upload records are append-only and scoped by sink, so re-uploads keep previous sink IDs. Cleanup only receives `sinkAssetId` values from confirmed upload records of the active sink, and records are removed only after the sink confirms removal. This guarantees that manually added files or frame items are not deleted, that a dry run does not mutate state or invoke upload callbacks, and that interrupted uploads are reconciled before selecting again.

### Unofficial Aura sync stays isolated

Aura has no stable public sync API for this project; future unofficial integration may rely on undocumented endpoints or session handling that can change or break. Such integration must live in a separate adapter or sidecar container behind the `FrameSink` contract, never in domain logic, `LocalStagingSink`, or state handling. The core scaffold remains usable through local staging or another sink if Aura integration is unavailable.

## Consequences

- Selection logic and cleanup safety can be tested without Immich or a real frame.
- Cleanup is conservative: only tracked IDs can be removed.
- The core stays minimal; storage adapters can be added or replaced independently.
- Aura-specific risk and credentials remain contained in one optional component.
