package dev.schaefer.immich.curator.domain;

import java.time.Instant;
import java.time.LocalDate;

public record FrameAsset(
        String assetId,
        String fileName,
        Instant takenAt,
        Integer width,
        Integer height,
        LocalDate captureDate) {

    public FrameAsset(String assetId, String fileName, Instant takenAt) {
        this(assetId, fileName, takenAt, null, null, null);
    }
}
