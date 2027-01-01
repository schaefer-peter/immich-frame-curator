package dev.schaefer.immich.manifest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class ManifestFiles {

    public static final String MANIFEST_FILE = "manifest.json";

    private ManifestFiles() {
    }

    public static Path manifestFile(Path stagingDirectory) {
        Objects.requireNonNull(stagingDirectory, "stagingDirectory");
        return stagingDirectory.toAbsolutePath().normalize().resolve(MANIFEST_FILE);
    }

    public static Optional<String> readBatchId(Path stagingDirectory, ObjectMapper objectMapper) {
        Objects.requireNonNull(objectMapper, "objectMapper");
        Path manifestFile = manifestFile(stagingDirectory);
        if (!Files.isRegularFile(manifestFile)) {
            return Optional.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(manifestFile.toFile());
            if (root == null || !root.isObject()) {
                throw new IllegalStateException("Manifest must be a JSON object: " + manifestFile);
            }
            Manifest manifest = objectMapper.treeToValue(root, Manifest.class);
            if (manifest == null) {
                throw new IllegalStateException("Manifest must not be null: " + manifestFile);
            }
            String batchId = manifest.batchId();
            if (batchId == null || batchId.isBlank()) {
                throw new IllegalStateException("Manifest batchId must not be blank: " + manifestFile);
            }
            try {
                BatchIds.requireSafe(batchId);
            } catch (IllegalArgumentException failure) {
                throw new IllegalStateException(failure.getMessage(), failure);
            }
            return Optional.of(batchId);
        } catch (IllegalStateException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to read manifest: " + manifestFile, failure);
        }
    }
}
