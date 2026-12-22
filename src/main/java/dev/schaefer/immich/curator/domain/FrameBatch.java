package dev.schaefer.immich.curator.domain;

import java.time.Instant;
import java.util.List;

public record FrameBatch(List<FrameAsset> assets, Instant createdAt) {

    public FrameBatch {
        assets = assets == null ? List.of() : List.copyOf(assets);
    }

    public List<String> assetIds() {
        return assets.stream().map(FrameAsset::assetId).toList();
    }
}
