package dev.schaefer.immich.sidecar.ports;

/**
 * One tracked asset to remove during cleanup. The sink asset ID keys the cleanup outcome and
 * state retention; the local identifier is the identifier Aura's remove_asset endpoint accepts.
 */
public record CleanupAsset(String sinkAssetId, String localIdentifier) {

    public CleanupAsset {
        if (sinkAssetId == null || sinkAssetId.isBlank()) {
            throw new IllegalArgumentException("Cleanup sink asset ID must not be blank");
        }
        if (localIdentifier == null || localIdentifier.isBlank()) {
            throw new IllegalArgumentException("Cleanup local identifier must not be blank");
        }
    }
}
