package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.PendingUpload;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.domain.UploadedAsset;
import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Pure curator-state transitions kept separate from selection, lifecycle orchestration, and
 * pruning in {@link SeasonalCuratorService}.
 */
final class CuratorStateTransitions {

    private CuratorStateTransitions() {
    }

    static CuratorState addPendingUploads(
            CuratorState state,
            List<ScoredAsset> selected,
            String sinkId,
            String batchId,
            Instant now) {
        List<PendingUpload> pendingUploads = new ArrayList<>(state.pendingUploads());
        for (ScoredAsset scored : selected) {
            String immichAssetId = scored.asset().id();
            boolean alreadyPending = pendingUploads.stream()
                    .anyMatch(pending -> sinkId.equals(pending.sinkId())
                            && immichAssetId.equals(pending.immichAssetId()));
            if (!alreadyPending) {
                pendingUploads.add(new PendingUpload(immichAssetId, sinkId, batchId, now));
            }
        }
        return copyWith(
                state,
                state.lastShownAt(),
                state.uploadedAssets(),
                pendingUploads,
                state.lastSuccessfulRunDate());
    }

    static CuratorState retainPendingForStagedAssets(
            CuratorState state,
            String sinkId,
            Set<String> selectedIds,
            Set<String> stagedIds) {
        List<PendingUpload> pendingUploads = state.pendingUploads().stream()
                .filter(pending -> !sinkId.equals(pending.sinkId())
                        || !selectedIds.contains(pending.immichAssetId())
                        || stagedIds.contains(pending.immichAssetId()))
                .toList();
        return copyWith(
                state,
                state.lastShownAt(),
                state.uploadedAssets(),
                pendingUploads,
                state.lastSuccessfulRunDate());
    }

    static CuratorState recordUpload(CuratorState state, UploadedAsset upload) {
        Map<String, Instant> lastShownAt = new HashMap<>(state.lastShownAt());
        lastShownAt.put(upload.immichAssetId(), upload.uploadedAt());
        List<UploadedAsset> uploadedAssets = new ArrayList<>(state.uploadedAssets());
        boolean alreadyRecorded = uploadedAssets.stream()
                .anyMatch(existing -> upload.sinkId().equals(existing.sinkId())
                        && upload.sinkAssetId().equals(existing.sinkAssetId()));
        if (!alreadyRecorded) {
            uploadedAssets.add(upload);
        }
        List<PendingUpload> pendingUploads = state.pendingUploads().stream()
                .filter(pending -> !(upload.sinkId().equals(pending.sinkId())
                        && upload.immichAssetId().equals(pending.immichAssetId())))
                .toList();
        return copyWith(
                state,
                lastShownAt,
                uploadedAssets,
                pendingUploads,
                state.lastSuccessfulRunDate());
    }

    static CuratorState recordSuccessfulRun(CuratorState state, LocalDate date) {
        return copyWith(
                state,
                state.lastShownAt(),
                state.uploadedAssets(),
                state.pendingUploads(),
                date);
    }

    static Optional<Instant> existingUploadedAt(
            CuratorState state, String sinkId, String sinkAssetId) {
        return state.uploadedAssets().stream()
                .filter(asset -> sinkId.equals(asset.sinkId())
                        && sinkAssetId.equals(asset.sinkAssetId()))
                .map(UploadedAsset::uploadedAt)
                .findFirst();
    }

    static boolean isOpenResult(Optional<BatchResult> result) {
        if (result.isEmpty()) {
            return true;
        }
        BatchResult batchResult = result.get();
        if (batchResult.dryRun()) {
            return true;
        }
        BatchStatus status = batchResult.status();
        return status == BatchStatus.PARTIAL || status == BatchStatus.FAILED;
    }

    static CuratorState markBatchDiscarded(CuratorState state, String batchId) {
        if (state.discardedBatchIds().contains(batchId)) {
            return state;
        }
        List<String> discardedBatchIds = new ArrayList<>(state.discardedBatchIds());
        discardedBatchIds.add(batchId);
        return new CuratorState(
                state.lastShownAt(),
                state.uploadedAssets(),
                state.pendingUploads(),
                state.lastSuccessfulRunDate(),
                discardedBatchIds,
                state.reconciledBatchIds());
    }

    static CuratorState addReconciledBatchId(CuratorState state, String batchId) {
        if (state.reconciledBatchIds().contains(batchId)) {
            return state;
        }
        List<String> reconciledBatchIds = new ArrayList<>(state.reconciledBatchIds());
        reconciledBatchIds.add(batchId);
        return new CuratorState(
                state.lastShownAt(),
                state.uploadedAssets(),
                state.pendingUploads(),
                state.lastSuccessfulRunDate(),
                state.discardedBatchIds(),
                reconciledBatchIds);
    }

    static CuratorState copyWith(
            CuratorState state,
            Map<String, Instant> lastShownAt,
            List<UploadedAsset> uploadedAssets,
            List<PendingUpload> pendingUploads,
            LocalDate lastSuccessfulRunDate) {
        return new CuratorState(
                lastShownAt,
                uploadedAssets,
                pendingUploads,
                lastSuccessfulRunDate,
                state.discardedBatchIds(),
                state.reconciledBatchIds());
    }
}
