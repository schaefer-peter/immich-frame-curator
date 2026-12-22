package dev.schaefer.immich.curator.domain;

import java.time.Instant;

public record PendingUpload(
        String immichAssetId,
        String sinkId,
        String batchId,
        Instant startedAt) {
}
