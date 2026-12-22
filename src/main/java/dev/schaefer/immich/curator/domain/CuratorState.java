package dev.schaefer.immich.curator.domain;

import java.time.Instant;
import java.util.Map;
import java.util.Set;

public record CuratorState(
        Map<String, Instant> lastShownAt,
        Map<String, Set<String>> trackedAssetIdsBySink) {

    public CuratorState {
        lastShownAt = lastShownAt == null ? Map.of() : Map.copyOf(lastShownAt);
        trackedAssetIdsBySink = trackedAssetIdsBySink == null ? Map.of() : Map.copyOf(trackedAssetIdsBySink);
    }

    public static CuratorState empty() {
        return new CuratorState(Map.of(), Map.of());
    }
}
