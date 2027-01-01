package dev.schaefer.immich.curator.adapters.fs;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchStatus;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class BatchLifecycleFiles {

    private static final String MANIFEST_FILE = "manifest.json";
    private static final String BATCHES_DIRECTORY = "batches";
    private static final String RESULT_SUFFIX = ".json";

    private final Path stagingDirectory;
    private final Path resultsDirectory;
    private final ObjectMapper objectMapper;

    public BatchLifecycleFiles(
            Path stagingDirectory, Path sidecarResultsDirectory, ObjectMapper objectMapper) {
        this.stagingDirectory = Objects.requireNonNull(stagingDirectory, "stagingDirectory")
                .toAbsolutePath()
                .normalize();
        this.resultsDirectory = Objects.requireNonNull(sidecarResultsDirectory, "sidecarResultsDirectory")
                .toAbsolutePath()
                .normalize();
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    public Optional<String> currentManifestBatchId() {
        Path manifestFile = stagingDirectory.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            return Optional.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(manifestFile.toFile());
            if (root == null || !root.isObject()) {
                throw new IllegalStateException("Manifest must be a JSON object: " + manifestFile);
            }
            JsonNode batchIdNode = root.get("batchId");
            if (batchIdNode == null || !batchIdNode.isString() || batchIdNode.asString().isBlank()) {
                throw new IllegalStateException("Manifest batchId must not be blank: " + manifestFile);
            }
            String batchId = batchIdNode.asString();
            validateBatchId(batchId);
            return Optional.of(batchId);
        } catch (IllegalStateException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to read manifest: " + manifestFile, failure);
        }
    }

    public Optional<BatchResult> findResult(String batchId) {
        Path resultFile = resultFile(batchId);
        if (!Files.isRegularFile(resultFile)) {
            return Optional.empty();
        }
        return Optional.of(readResult(resultFile, batchId));
    }

    public List<BatchResult> readResults() {
        if (!Files.isDirectory(resultsDirectory)) {
            return List.of();
        }
        List<BatchResult> results;
        try (Stream<Path> entries = Files.list(resultsDirectory)) {
            results = entries
                    .filter(Files::isRegularFile)
                    .filter(path -> fileName(path).endsWith(RESULT_SUFFIX))
                    .sorted(Comparator.comparing(BatchLifecycleFiles::fileName))
                    .map(this::readResultEntry)
                    .toList();
        } catch (IOException failure) {
            throw new UncheckedIOException(
                    "Failed to list sidecar results in " + resultsDirectory, failure);
        }
        return results;
    }

    public Set<String> retainedSuccessfulBatchIds(String currentBatchId, int retention) {
        Map<String, Instant> successful = new HashMap<>();
        for (BatchResult result : readResults()) {
            if (result.status() != BatchStatus.SUCCESS || result.batchId() == null) {
                continue;
            }
            Instant finished = result.finishedAt() != null
                    ? result.finishedAt()
                    : result.startedAt() != null ? result.startedAt() : Instant.EPOCH;
            successful.merge(
                    result.batchId(),
                    finished,
                    (existing, candidate) -> existing.isAfter(candidate) ? existing : candidate);
        }
        List<Map.Entry<String, Instant>> ordered = successful.entrySet().stream()
                .sorted(Comparator.comparing((Map.Entry<String, Instant> entry) -> entry.getValue())
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .toList();
        Set<String> retained = new LinkedHashSet<>();
        if (currentBatchId != null) {
            retained.add(currentBatchId);
        }
        for (Map.Entry<String, Instant> entry : ordered) {
            if (retained.size() >= retention) {
                break;
            }
            retained.add(entry.getKey());
        }
        return retained;
    }

    public void pruneBatchDirectories(Set<String> retainedBatchIds) {
        Objects.requireNonNull(retainedBatchIds, "retainedBatchIds");
        Path batchesDirectory = stagingDirectory.resolve(BATCHES_DIRECTORY).normalize();
        if (!batchesDirectory.startsWith(stagingDirectory)
                || !Files.isDirectory(batchesDirectory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        List<Path> entries;
        try (Stream<Path> stream = Files.list(batchesDirectory)) {
            entries = stream.toList();
        } catch (IOException failure) {
            throw new UncheckedIOException(
                    "Failed to list staging batch directories in " + batchesDirectory, failure);
        }
        for (Path entry : entries) {
            Path normalized = entry.toAbsolutePath().normalize();
            if (!batchesDirectory.equals(normalized.getParent())) {
                continue;
            }
            if (!Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            String batchId = fileName(normalized);
            if (retainedBatchIds.contains(batchId)) {
                continue;
            }
            deleteDirectoryTree(normalized, batchesDirectory);
        }
    }

    private BatchResult readResultEntry(Path resultFile) {
        String fileName = fileName(resultFile);
        String expectedBatchId = fileName.substring(0, fileName.length() - RESULT_SUFFIX.length());
        try {
            validateBatchId(expectedBatchId);
        } catch (IllegalArgumentException failure) {
            throw new IllegalStateException("Invalid sidecar result file name: " + resultFile, failure);
        }
        return readResult(resultFile, expectedBatchId);
    }

    private BatchResult readResult(Path resultFile, String expectedBatchId) {
        BatchResult result;
        try {
            result = objectMapper.readValue(resultFile.toFile(), BatchResult.class);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to read sidecar result: " + resultFile, failure);
        }
        if (result == null) {
            throw new IllegalStateException("Sidecar result must not be null: " + resultFile);
        }
        if (result.status() == null) {
            throw new IllegalStateException("Sidecar result status must not be null: " + resultFile);
        }
        if (result.batchId() == null || result.batchId().isBlank()) {
            return new BatchResult(
                    result.schemaVersion(),
                    expectedBatchId,
                    result.status(),
                    result.startedAt(),
                    result.finishedAt(),
                    result.items());
        }
        if (!expectedBatchId.equals(result.batchId())) {
            throw new IllegalStateException(
                    "Sidecar result batchId " + result.batchId()
                            + " does not match file " + resultFile);
        }
        return result;
    }

    private Path resultFile(String batchId) {
        validateBatchId(batchId);
        Path resultFile = resultsDirectory.resolve(batchId + RESULT_SUFFIX).normalize();
        if (!resultFile.startsWith(resultsDirectory)) {
            throw new IllegalArgumentException("Unsafe batchId: " + batchId);
        }
        return resultFile;
    }

    private static String fileName(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) {
            throw new IllegalStateException("Path has no file name: " + path);
        }
        return fileName.toString();
    }

    private static void validateBatchId(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            throw new IllegalArgumentException("batchId must not be blank");
        }
        if (batchId.contains("..")
                || batchId.indexOf('/') >= 0
                || batchId.indexOf('\\') >= 0
                || batchId.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("Unsafe batchId: " + batchId);
        }
    }

    private static void deleteDirectoryTree(Path directory, Path batchesDirectory) {
        if (!directory.startsWith(batchesDirectory)) {
            throw new IllegalStateException(
                    "Refusing to prune path outside staging batches directory: " + directory);
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                if (!path.startsWith(batchesDirectory)) {
                    throw new IllegalStateException(
                            "Refusing to prune path outside staging batches directory: " + path);
                }
                Files.deleteIfExists(path);
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to prune staging batch directory " + directory, failure);
        }
    }
}
