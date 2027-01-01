package dev.schaefer.immich.sidecar.adapters.state;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchResultFiles;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.ports.BatchResultStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class FileBatchResultStore implements BatchResultStore {

    private static final String RESULTS_DIRECTORY = "results";

    private final Path resultsDirectory;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Inject
    public FileBatchResultStore(SidecarConfig config) {
        this(config.stateDir());
    }

    public FileBatchResultStore(Path stateDir) {
        Path normalized = Objects.requireNonNull(stateDir, "stateDir")
                .toAbsolutePath()
                .normalize();
        this.resultsDirectory = normalized.resolve(RESULTS_DIRECTORY);
    }

    @Override
    public Optional<BatchResult> find(String batchId) {
        return BatchResultFiles.find(resultsDirectory, batchId, objectMapper);
    }

    @Override
    public void save(BatchResult result) {
        Objects.requireNonNull(result, "result");
        BatchResultFiles.save(resultsDirectory, result, objectMapper);
    }
}
