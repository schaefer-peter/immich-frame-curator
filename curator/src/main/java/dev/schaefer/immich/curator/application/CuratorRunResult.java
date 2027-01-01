package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import java.util.List;

public record CuratorRunResult(
        List<ScoredAsset> selectedAssets,
        FrameSyncResult syncResult,
        boolean dryRun,
        boolean alreadyRanToday,
        int fetchedCandidates,
        int seasonalMatches,
        int deduplicatedCandidates,
        int availableAfterCooldownCandidates,
        boolean skippedDueToOpenBatch,
        String openBatchId) {

    public CuratorRunResult {
        selectedAssets = selectedAssets == null ? List.of() : List.copyOf(selectedAssets);
    }

    public CuratorRunResult(
            List<ScoredAsset> selectedAssets,
            FrameSyncResult syncResult,
            boolean dryRun,
            boolean alreadyRanToday,
            int fetchedCandidates,
            int seasonalMatches,
            int deduplicatedCandidates,
            int availableAfterCooldownCandidates) {
        this(
                selectedAssets,
                syncResult,
                dryRun,
                alreadyRanToday,
                fetchedCandidates,
                seasonalMatches,
                deduplicatedCandidates,
                availableAfterCooldownCandidates,
                false,
                null);
    }

    public CuratorRunResult(
            List<ScoredAsset> selectedAssets,
            FrameSyncResult syncResult,
            boolean dryRun) {
        this(selectedAssets, syncResult, dryRun, false, 0, 0, 0, 0);
    }

    public CuratorRunResult(
            List<ScoredAsset> selectedAssets,
            FrameSyncResult syncResult,
            boolean dryRun,
            boolean alreadyRanToday) {
        this(selectedAssets, syncResult, dryRun, alreadyRanToday, 0, 0, 0, 0);
    }
}
