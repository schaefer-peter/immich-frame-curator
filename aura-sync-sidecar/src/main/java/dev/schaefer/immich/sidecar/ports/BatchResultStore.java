package dev.schaefer.immich.sidecar.ports;

import dev.schaefer.immich.manifest.BatchResult;
import java.util.Optional;

public interface BatchResultStore {

    Optional<BatchResult> find(String batchId);

    void save(BatchResult result);
}
