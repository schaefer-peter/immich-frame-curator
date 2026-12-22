package dev.schaefer.immich.curator.ports;

import java.util.List;

public record FrameSyncResult(String sinkId, boolean dryRun, boolean applied, List<String> assetIds) {

    public FrameSyncResult {
        assetIds = assetIds == null ? List.of() : List.copyOf(assetIds);
    }
}
