package dev.schaefer.immich.sidecar.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dev.schaefer.immich.manifest.BatchStatus;
import java.time.Instant;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record SidecarState(
        int schemaVersion,
        String lastBatchId,
        BatchStatus lastBatchStatus,
        Instant updatedAt,
        List<TrackedAsset> trackedAssets) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public SidecarState {
        trackedAssets = trackedAssets == null ? List.of() : List.copyOf(trackedAssets);
    }

    public static SidecarState empty() {
        return new SidecarState(CURRENT_SCHEMA_VERSION, null, null, null, List.of());
    }
}
