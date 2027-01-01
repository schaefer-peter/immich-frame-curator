package dev.schaefer.immich.manifest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BatchResultItem(
        String assetId,
        String localIdentifier,
        String sinkAssetId,
        ItemStatus status,
        int attempts,
        String error,
        Instant startedAt,
        Instant finishedAt) {
}
