package dev.schaefer.immich.sidecar.ports;

public interface UploadPort {

    String adapterName();

    UploadOutcome upload(UploadRequest request);

    CleanupOutcome cleanup(CleanupRequest request);
}
