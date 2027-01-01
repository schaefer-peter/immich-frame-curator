package dev.schaefer.immich.curator.adapters.sink;

import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.FrameUpload;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

public class NoopAuraFrameSink implements FrameSink {

    public static final String ID = "aura-noop";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public FrameSyncResult sync(FrameBatch batch, boolean dryRun, Consumer<FrameUpload> onUploaded) {
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(onUploaded, "onUploaded");
        return new FrameSyncResult(ID, dryRun, false, List.of());
    }

    @Override
    public Optional<String> findSinkAssetId(String immichAssetId) {
        return Optional.empty();
    }

    @Override
    public FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun) {
        return new FrameCleanupResult(ID, dryRun, false, List.of());
    }
}
