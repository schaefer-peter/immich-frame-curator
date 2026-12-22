package dev.schaefer.immich.curator.domain;

import java.time.Instant;
import java.util.Map;

public record CuratorState(
        Map<String, Instant> lastShownAt,
        Map<String, UploadedAsset> uploadedAssets) {

    public CuratorState {
        lastShownAt = lastShownAt == null ? Map.of() : Map.copyOf(lastShownAt);
        uploadedAssets = uploadedAssets == null ? Map.of() : Map.copyOf(uploadedAssets);
    }

    public static CuratorState empty() {
        return new CuratorState(Map.of(), Map.of());
    }
}
