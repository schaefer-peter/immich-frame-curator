package dev.schaefer.immich.curator.adapters.fs;

import dev.schaefer.immich.manifest.AtomicFiles;
import dev.schaefer.immich.manifest.BatchIds;
import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchResultFiles;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.CleanupStatus;
import dev.schaefer.immich.manifest.ManifestFiles;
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
import tools.jackson.databind.ObjectMapper;

public final class BatchLifecycleFiles {

    private static final String BATCHES_DIRECTORY = "batches";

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
        return ManifestFiles.readBatchId(stagingDirectory, objectMapper);
    }

    public Optional<BatchResult> findResult(String batchId) {
        return BatchResultFiles.find(resultsDirectory, batchId, objectMapper);
    }

    public List<BatchResult> readResults() {
        if (!Files.isDirectory(resultsDirectory)) {
            return List.of();
        }
        List<BatchResult> results;
        try (Stream<Path> entries = Files.list(resultsDirectory)) {
            results = entries
                    .filter(Files::isRegularFile)
                    .filter(path -> fileName(path).endsWith(BatchResultFiles.RESULT_SUFFIX))
                    .sorted(Comparator.comparing(BatchLifecycleFiles::fileName))
                    .map(this::readResultEntry)
                    .filter(result -> !result.dryRun())
                    .toList();
        } catch (IOException failure) {
            throw new UncheckedIOException(
                    "Failed to list sidecar results in " + resultsDirectory, failure);
        }
        return results;
    }

    public void markDiscarded(String batchId, Optional<BatchResult> existing, Instant now) {
        BatchIds.requireSafe(batchId);
        Objects.requireNonNull(now, "now");
        BatchResult previous = existing == null ? null : existing.orElse(null);
        Instant startedAt = previous != null && previous.startedAt() != null
                ? previous.startedAt()
                : now;
        List<dev.schaefer.immich.manifest.BatchResultItem> items =
                previous == null ? List.of() : previous.items();
        BatchResult discarded = new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                batchId,
                BatchStatus.DISCARDED,
                startedAt,
                now,
                items,
                CleanupStatus.SKIPPED,
                null);
        Path resultFile = BatchResultFiles.resultFile(resultsDirectory, batchId);
        try {
            AtomicFiles.writeJson(resultFile, discarded, objectMapper);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to write discarded batch result: " + resultFile, failure);
        }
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
        String expectedBatchId = fileName.substring(0, fileName.length() - BatchResultFiles.RESULT_SUFFIX.length());
        try {
            BatchIds.requireSafe(expectedBatchId);
        } catch (IllegalArgumentException failure) {
            throw new IllegalStateException("Invalid sidecar result file name: " + resultFile, failure);
        }
        return BatchResultFiles.read(resultFile, expectedBatchId, objectMapper);
    }

    private static String fileName(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) {
            throw new IllegalStateException("Path has no file name: " + path);
        }
        return fileName.toString();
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
