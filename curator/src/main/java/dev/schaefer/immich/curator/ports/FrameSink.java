package dev.schaefer.immich.curator.ports;

import dev.schaefer.immich.curator.domain.FrameBatch;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

public interface FrameSink {

    String id();

    /**
     * Whether sync confirms Aura uploads via onUploaded or FrameSyncResult sink asset IDs.
     * Staging-only sinks return false and leave upload confirmation to sidecar result
     * reconciliation.
     */
    default boolean confirmsUploads() {
        return true;
    }

    /**
     * Stages or syncs a batch. With dryRun = true no files or remote state may change and
     * onUploaded must not be invoked. For live syncs, invoke onUploaded after each asset is
     * uploaded so the caller can persist it immediately. Exceptions thrown by onUploaded must
     * propagate.
     */
    FrameSyncResult sync(FrameBatch batch, boolean dryRun, Consumer<FrameUpload> onUploaded);

    /**
     * Read-only lookup for reconciling an interrupted upload. Returns the sink asset ID only if
     * this sink holds an asset previously created by the curator for the given Immich asset.
     */
    Optional<String> findSinkAssetId(String immichAssetId);

    /**
     * Removes only the supplied tracked asset IDs. Never scans for or deletes untracked items.
     */
    FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun);
}
