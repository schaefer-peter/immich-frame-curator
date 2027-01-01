package dev.schaefer.immich.sidecar.ports;

import java.util.Set;

public record CleanupOutcome(
        boolean success,
        Set<String> removedSinkAssetIds,
        Set<String> failedSinkAssetIds,
        String error,
        boolean retryable) {

    public CleanupOutcome {
        removedSinkAssetIds = removedSinkAssetIds == null ? Set.of() : Set.copyOf(removedSinkAssetIds);
        failedSinkAssetIds = failedSinkAssetIds == null ? Set.of() : Set.copyOf(failedSinkAssetIds);
    }

    public static CleanupOutcome success(Set<String> removedSinkAssetIds) {
        return new CleanupOutcome(true, removedSinkAssetIds, Set.of(), null, false);
    }

    public static CleanupOutcome failure(
            String error, Set<String> removedSinkAssetIds, Set<String> failedSinkAssetIds) {
        return failure(error, removedSinkAssetIds, failedSinkAssetIds, true);
    }

    public static CleanupOutcome failure(
            String error,
            Set<String> removedSinkAssetIds,
            Set<String> failedSinkAssetIds,
            boolean retryable) {
        return new CleanupOutcome(false, removedSinkAssetIds, failedSinkAssetIds, error, retryable);
    }
}
