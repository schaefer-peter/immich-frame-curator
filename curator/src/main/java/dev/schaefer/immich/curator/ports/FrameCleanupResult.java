package dev.schaefer.immich.curator.ports;

import java.util.List;

public record FrameCleanupResult(
        String sinkId,
        boolean dryRun,
        boolean applied,
        List<String> removedAssetIds) {

    public FrameCleanupResult {
        removedAssetIds = removedAssetIds == null ? List.of() : List.copyOf(removedAssetIds);
    }
}
