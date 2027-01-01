package dev.schaefer.immich.sidecar.ports;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public record CleanupRequest(
        String sinkId,
        List<CleanupAsset> assets) {

    public CleanupRequest {
        Objects.requireNonNull(sinkId, "sinkId");
        assets = assets == null ? List.of() : List.copyOf(assets);
        for (CleanupAsset asset : assets) {
            if (asset == null) {
                throw new IllegalArgumentException("Cleanup assets must not contain null entries");
            }
        }
    }

    /**
     * Compatibility constructor for callers that only have sink asset IDs. Aura cleanup requires
     * the local identifier and fails clearly when it is absent.
     */
    public CleanupRequest(String sinkId, Set<String> sinkAssetIds) {
        this(
                sinkId,
                sinkAssetIds == null
                        ? List.of()
                        : sinkAssetIds.stream()
                                .map(sinkAssetId -> new CleanupAsset(sinkAssetId, null))
                                .toList());
    }

    public Set<String> sinkAssetIds() {
        Set<String> ids = new LinkedHashSet<>();
        for (CleanupAsset asset : assets) {
            ids.add(asset.sinkAssetId());
        }
        return Set.copyOf(ids);
    }
}
