package dev.schaefer.immich.curator.domain;

import java.time.Instant;
import java.time.LocalDateTime;

public record ImmichAsset(
        String id,
        String type,
        String fileName,
        Instant takenAt,
        boolean favorite,
        boolean archived,
        boolean trashed,
        Integer width,
        Integer height,
        LocalDateTime localDateTime) {

    public ImmichAsset(
            String id,
            String type,
            String fileName,
            Instant takenAt,
            boolean favorite,
            boolean archived,
            boolean trashed,
            Integer width,
            Integer height) {
        this(id, type, fileName, takenAt, favorite, archived, trashed, width, height, null);
    }

    public boolean isVideo() {
        return "VIDEO".equalsIgnoreCase(type);
    }
}
