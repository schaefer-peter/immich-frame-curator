package dev.schaefer.immich.sidecar.adapters.upload.aura;

import java.util.Objects;

public record AuraS3UploadRequest(
        String bucket,
        String region,
        String identityPoolId,
        String key,
        byte[] bytes,
        String contentType) {

    public AuraS3UploadRequest {
        requireText(bucket, "bucket");
        requireText(region, "region");
        requireText(identityPoolId, "identityPoolId");
        requireText(key, "key");
        Objects.requireNonNull(bytes, "bytes");
        requireText(contentType, "contentType");
        bytes = bytes.clone();
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
