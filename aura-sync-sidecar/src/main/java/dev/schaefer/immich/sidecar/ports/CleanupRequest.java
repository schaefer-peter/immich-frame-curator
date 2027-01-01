package dev.schaefer.immich.sidecar.ports;

import java.util.List;
import java.util.Objects;

public record CleanupRequest(
        String sinkId,
        List<CleanupAsset> assets) {

    public CleanupRequest {
        Objects.requireNonNull(sinkId, "sinkId");
        assets = assets == null ? List.of() : List.copyOf(assets);
    }
}
