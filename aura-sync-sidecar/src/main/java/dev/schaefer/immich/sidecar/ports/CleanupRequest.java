package dev.schaefer.immich.sidecar.ports;

import java.util.Objects;
import java.util.Set;

public record CleanupRequest(
        String sinkId,
        Set<String> sinkAssetIds) {

    public CleanupRequest {
        Objects.requireNonNull(sinkId, "sinkId");
        sinkAssetIds = sinkAssetIds == null ? Set.of() : Set.copyOf(sinkAssetIds);
    }
}
