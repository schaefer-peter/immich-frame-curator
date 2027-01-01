package dev.schaefer.immich.sidecar.ports;

import dev.schaefer.immich.manifest.ItemStatus;
import java.util.Objects;

public record UploadOutcome(
        ItemStatus status,
        String sinkAssetId,
        String error,
        int attempts) {

    public UploadOutcome {
        Objects.requireNonNull(status, "status");
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must not be negative");
        }
    }

    public static UploadOutcome uploaded(String sinkAssetId) {
        return new UploadOutcome(ItemStatus.UPLOADED, sinkAssetId, null, 1);
    }

    public static UploadOutcome skipped(String sinkAssetId, String reason) {
        return new UploadOutcome(ItemStatus.SKIPPED, sinkAssetId, reason, 0);
    }

    public static UploadOutcome failed(String error) {
        return new UploadOutcome(ItemStatus.FAILED, null, error, 1);
    }
}
