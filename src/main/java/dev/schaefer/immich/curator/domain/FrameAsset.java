package dev.schaefer.immich.curator.domain;

import java.time.Instant;

public record FrameAsset(String assetId, String fileName, Instant takenAt) {
}
