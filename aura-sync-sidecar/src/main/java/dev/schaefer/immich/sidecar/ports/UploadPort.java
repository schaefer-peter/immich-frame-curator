package dev.schaefer.immich.sidecar.ports;

public interface UploadPort {

    String adapterName();

    default boolean dryRun() {
        return false;
    }

    default boolean supportsCleanup() {
        return true;
    }

    UploadOutcome upload(UploadRequest request);

    CleanupOutcome cleanup(CleanupRequest request);
}
