package dev.schaefer.immich.curator.domain;

import java.time.Instant;

public record ImmichAsset(
        String id,
        String type,
        String fileName,
        Instant takenAt,
        boolean favorite,
        boolean archived,
        boolean trashed,
        Integer width,
        Integer height) {

    public boolean isVideo() {
        return "VIDEO".equalsIgnoreCase(type);
    }
}
