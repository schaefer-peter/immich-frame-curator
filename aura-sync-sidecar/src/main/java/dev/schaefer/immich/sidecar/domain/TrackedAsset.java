package dev.schaefer.immich.sidecar.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TrackedAsset(
        String batchId,
        String assetId,
        String localIdentifier,
        String sinkAssetId,
        Instant uploadedAt) {
}
