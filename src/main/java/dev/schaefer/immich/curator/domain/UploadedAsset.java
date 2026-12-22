package dev.schaefer.immich.curator.domain;

import java.time.Instant;

public record UploadedAsset(
        String immichAssetId,
        String sinkId,
        String sinkAssetId,
        String batchId,
        Instant uploadedAt) {
}
