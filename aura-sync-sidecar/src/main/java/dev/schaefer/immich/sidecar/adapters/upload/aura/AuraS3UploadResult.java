package dev.schaefer.immich.sidecar.adapters.upload.aura;

import java.util.Objects;

public record AuraS3UploadResult(
        String key,
        String etag) {

    public AuraS3UploadResult {
        Objects.requireNonNull(key, "key");
        if (key.isBlank()) {
            throw new IllegalArgumentException("key must not be blank");
        }
    }
}
