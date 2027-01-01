package dev.schaefer.immich.curator.domain;

import dev.schaefer.immich.manifest.ManifestWindow;
import java.time.Instant;
import java.util.List;

public record FrameBatch(
        String batchId,
        List<FrameAsset> assets,
        Instant createdAt,
        ManifestWindow window) {

    public FrameBatch {
        assets = assets == null ? List.of() : List.copyOf(assets);
        if (batchId == null || batchId.isBlank()) {
            batchId = "batch-" + (createdAt == null ? "0" : createdAt.toEpochMilli());
        }
    }

    public FrameBatch(List<FrameAsset> assets, Instant createdAt) {
        this(null, assets, createdAt, null);
    }

    public FrameBatch(String batchId, List<FrameAsset> assets, Instant createdAt) {
        this(batchId, assets, createdAt, null);
    }

    public List<String> assetIds() {
        return assets.stream().map(FrameAsset::assetId).toList();
    }
}
