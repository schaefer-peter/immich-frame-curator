package dev.schaefer.immich.sidecar.ports;

import dev.schaefer.immich.manifest.ItemStatus;
import java.util.Objects;

public record UploadOutcome(
        ItemStatus status,
        String sinkAssetId,
        String error,
        int attempts,
        boolean retryable) {

    public UploadOutcome {
        Objects.requireNonNull(status, "status");
        if (attempts < 0) {
            throw new IllegalArgumentException("attempts must not be negative");
        }
        retryable = status == ItemStatus.FAILED && retryable;
    }

    public UploadOutcome(
            ItemStatus status,
            String sinkAssetId,
            String error,
            int attempts) {
        this(status, sinkAssetId, error, attempts, false);
    }

    public static UploadOutcome uploaded(String sinkAssetId) {
        return new UploadOutcome(ItemStatus.UPLOADED, sinkAssetId, null, 1);
    }

    public static UploadOutcome skipped(String sinkAssetId, String reason) {
        return new UploadOutcome(ItemStatus.SKIPPED, sinkAssetId, reason, 0);
    }

    public static UploadOutcome failed(String error) {
        return new UploadOutcome(ItemStatus.FAILED, null, error, 1, false);
    }

    public static UploadOutcome failedWithSinkAssetId(
            String sinkAssetId, String error, int attempts, boolean retryable) {
        if (sinkAssetId == null || sinkAssetId.isBlank()) {
            throw new IllegalArgumentException("Failed upload outcome sink asset ID must not be blank");
        }
        return new UploadOutcome(ItemStatus.FAILED, sinkAssetId, error, attempts, retryable);
    }

    public static UploadOutcome retryableFailure(String error, int attempts) {
        return new UploadOutcome(ItemStatus.FAILED, null, error, attempts, true);
    }
}
