package dev.schaefer.immich.curator.ports;

import java.util.List;
import java.util.Map;

public record FrameSyncResult(
        String sinkId,
        boolean dryRun,
        boolean applied,
        List<String> assetIds,
        Map<String, String> sinkAssetIds) {

    public FrameSyncResult {
        assetIds = assetIds == null ? List.of() : List.copyOf(assetIds);
        sinkAssetIds = sinkAssetIds == null ? Map.of() : Map.copyOf(sinkAssetIds);
    }

    public FrameSyncResult(String sinkId, boolean dryRun, boolean applied, List<String> assetIds) {
        this(sinkId, dryRun, applied, assetIds, Map.of());
    }

    public String sinkAssetIdFor(String immichAssetId) {
        return sinkAssetIds.getOrDefault(immichAssetId, immichAssetId);
    }
}
