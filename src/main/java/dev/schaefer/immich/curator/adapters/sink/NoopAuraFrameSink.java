package dev.schaefer.immich.curator.adapters.sink;

import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import java.util.List;
import java.util.Set;

public class NoopAuraFrameSink implements FrameSink {

    public static final String ID = "aura-noop";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public FrameSyncResult sync(FrameBatch batch, boolean dryRun) {
        return new FrameSyncResult(ID, dryRun, false, List.of());
    }

    @Override
    public FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun) {
        return new FrameCleanupResult(ID, dryRun, false, List.of());
    }
}
