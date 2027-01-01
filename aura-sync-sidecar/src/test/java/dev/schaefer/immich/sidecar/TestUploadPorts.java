package dev.schaefer.immich.sidecar;

import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.util.function.Function;

final class TestUploadPorts {

    private TestUploadPorts() {
    }

    static UploadPort port(
            String adapterName,
            Function<String, UploadOutcome> uploadHandler,
            Function<CleanupRequest, CleanupOutcome> cleanupHandler) {
        return new UploadPort() {
            @Override
            public String adapterName() {
                return adapterName;
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                return uploadHandler.apply(request.item().assetId());
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return cleanupHandler.apply(request);
            }
        };
    }
}
