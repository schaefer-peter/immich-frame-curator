package dev.schaefer.immich.sidecar.adapters.upload;

import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.util.Objects;
import java.util.Set;

public final class DryRunUploadAdapter implements UploadPort {

    public static final String NAME = "dry-run";

    @Override
    public String adapterName() {
        return NAME;
    }

    @Override
    public boolean dryRun() {
        return true;
    }

    @Override
    public boolean supportsCleanup() {
        return false;
    }

    @Override
    public UploadOutcome upload(UploadRequest request) {
        Objects.requireNonNull(request, "request");
        return UploadOutcome.uploaded(null);
    }

    @Override
    public CleanupOutcome cleanup(CleanupRequest request) {
        Objects.requireNonNull(request, "request");
        return CleanupOutcome.success(Set.of());
    }
}
