package dev.schaefer.immich.curator.ports;

import dev.schaefer.immich.curator.domain.ImmichAsset;
import java.util.List;
import java.util.Optional;

public interface ImmichAssetSource {

    List<ImmichAsset> fetchAssets();

    /**
     * Downloads the original binary for an asset. Transient failures are retried by the adapter.
     * Returns empty when the asset cannot be downloaded; callers skip it and continue with the
     * remaining selection.
     */
    default Optional<byte[]> downloadOriginal(String assetId) {
        return Optional.empty();
    }
}
