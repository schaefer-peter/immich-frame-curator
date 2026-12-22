package dev.schaefer.immich.curator.ports;

import dev.schaefer.immich.curator.domain.FrameBatch;
import java.util.Set;

public interface FrameSink {

    String id();

    /**
     * Stages or syncs a batch. A dry run must not change local files or remote state.
     */
    FrameSyncResult sync(FrameBatch batch, boolean dryRun);

    /**
     * Removes only the supplied tracked asset IDs. Never scans for or deletes untracked items.
     */
    FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun);
}
