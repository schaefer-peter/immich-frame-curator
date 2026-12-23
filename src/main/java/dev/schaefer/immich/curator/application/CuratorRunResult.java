package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import java.util.List;

public record CuratorRunResult(
        List<ScoredAsset> selectedAssets,
        FrameSyncResult syncResult,
        boolean dryRun,
        boolean alreadyRanToday) {

    public CuratorRunResult {
        selectedAssets = selectedAssets == null ? List.of() : List.copyOf(selectedAssets);
    }

    public CuratorRunResult(
            List<ScoredAsset> selectedAssets,
            FrameSyncResult syncResult,
            boolean dryRun) {
        this(selectedAssets, syncResult, dryRun, false);
    }
}
