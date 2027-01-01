package dev.schaefer.immich.sidecar.ports;

import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import java.util.Objects;

public record UploadRequest(
        Manifest manifest,
        ManifestItem item,
        String localIdentifier,
        PreparedImage image) {

    public UploadRequest {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(item, "item");
        Objects.requireNonNull(localIdentifier, "localIdentifier");
        if (localIdentifier.isBlank()) {
            throw new IllegalArgumentException("localIdentifier must not be blank");
        }
        Objects.requireNonNull(image, "image");
    }

    public String batchId() {
        return manifest.batchId();
    }

    public String sinkId() {
        return manifest.sinkId();
    }
}
