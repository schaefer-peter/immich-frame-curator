package dev.schaefer.immich.manifest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import tools.jackson.databind.ObjectMapper;

/**
 * Shared per-batch result file naming, reading, and writing for curator and sidecar. Results live at
 * {@code <resultsDirectory>/<batchId>.json} with a validated safe batchId segment.
 */
public final class BatchResultFiles {

    public static final String RESULT_SUFFIX = ".json";

    private BatchResultFiles() {
    }

    public static Path resultFile(Path resultsDirectory, String batchId) {
        Objects.requireNonNull(resultsDirectory, "resultsDirectory");
        BatchIds.requireSafe(batchId);
        Path directory = resultsDirectory.toAbsolutePath().normalize();
        Path resultFile = directory.resolve(batchId + RESULT_SUFFIX).normalize();
        if (!resultFile.startsWith(directory)) {
            throw new IllegalArgumentException("Unsafe batchId: " + batchId);
        }
        return resultFile;
    }

    public static Optional<BatchResult> find(
            Path resultsDirectory, String batchId, ObjectMapper objectMapper) {
        Objects.requireNonNull(objectMapper, "objectMapper");
        Path resultFile = resultFile(resultsDirectory, batchId);
        if (!Files.isRegularFile(resultFile)) {
            return Optional.empty();
        }
        return Optional.of(read(resultFile, batchId, objectMapper));
    }

    public static BatchResult read(
            Path resultFile, String expectedBatchId, ObjectMapper objectMapper) {
        Objects.requireNonNull(resultFile, "resultFile");
        Objects.requireNonNull(objectMapper, "objectMapper");
        BatchIds.requireSafe(expectedBatchId);
        BatchResult result;
        try {
            result = objectMapper.readValue(resultFile.toFile(), BatchResult.class);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to read batch result: " + resultFile, failure);
        }
        if (result == null) {
            throw new IllegalStateException("Sidecar result must not be null: " + resultFile);
        }
        if (result.status() == null) {
            throw new IllegalStateException("Sidecar result status must not be null: " + resultFile);
        }
        if (result.batchId() == null || result.batchId().isBlank()) {
            throw new IllegalStateException("Sidecar result batchId must not be blank: " + resultFile);
        }
        if (!expectedBatchId.equals(result.batchId())) {
            throw new IllegalStateException(
                    "Sidecar result batchId " + result.batchId()
                            + " does not match file " + resultFile);
        }
        return result;
    }

    public static void save(Path resultsDirectory, BatchResult result, ObjectMapper objectMapper) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(objectMapper, "objectMapper");
        Path resultFile = resultFile(resultsDirectory, result.batchId());
        try {
            AtomicFiles.writeJson(resultFile, result, objectMapper);
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException("Failed to write batch result: " + resultFile, failure);
        }
    }
}
