package dev.schaefer.immich.sidecar.adapters.state;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.sidecar.adapters.fs.AtomicFiles;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.ports.BatchResultStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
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
        Path resultFile = resultFile(batchId);
        if (!Files.isRegularFile(resultFile)) {
            return Optional.empty();
        }
        try {
            BatchResult result = objectMapper.readValue(resultFile.toFile(), BatchResult.class);
            if (result == null) {
                throw new IllegalStateException("Batch result must not be null: " + resultFile);
            }
            return Optional.of(result);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to read batch result: " + resultFile, failure);
        }
    }

    @Override
    public void save(BatchResult result) {
        Objects.requireNonNull(result, "result");
        Path resultFile = resultFile(result.batchId());
        try {
            AtomicFiles.writeJson(resultFile, result, objectMapper);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to write batch result: " + resultFile, failure);
        }
    }

    private Path resultFile(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            throw new IllegalArgumentException("batchId must not be blank");
        }
        if (batchId.contains("..")
                || batchId.indexOf('/') >= 0
                || batchId.indexOf('\\') >= 0
                || batchId.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Unsafe batchId: " + batchId);
        }
        Path resultFile = resultsDirectory.resolve(batchId + ".json").normalize();
        if (!resultFile.startsWith(resultsDirectory)) {
            throw new IllegalArgumentException("Unsafe batchId: " + batchId);
        }
        return resultFile;
    }
}
