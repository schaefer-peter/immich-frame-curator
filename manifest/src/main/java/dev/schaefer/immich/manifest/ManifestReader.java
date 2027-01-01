package dev.schaefer.immich.manifest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class ManifestReader {

    private final ObjectMapper objectMapper;

    @Inject
    public ManifestReader(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    public ManifestReader() {
        this(new ObjectMapper());
    }

    public String readBatchId(Path stagingDir) {
        if (stagingDir == null) {
            throw new IllegalArgumentException("stagingDir must not be null");
        }
        Path base = stagingDir.toAbsolutePath().normalize();
        Path manifestFile = ManifestFiles.manifestFile(base);
        if (!Files.isRegularFile(manifestFile)) {
            throw new IllegalArgumentException("Manifest file does not exist: " + manifestFile);
        }
        return ManifestFiles.readBatchId(base, objectMapper)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Manifest batchId is required: " + manifestFile));
    }

    public Manifest readAndValidate(Path stagingDir) {
        if (stagingDir == null) {
            throw new IllegalArgumentException("stagingDir must not be null");
        }
        Path base = stagingDir.toAbsolutePath().normalize();
        Path manifestFile = base.resolve(ManifestFiles.MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            throw new IllegalArgumentException("Manifest file does not exist: " + manifestFile);
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(manifestFile.toFile());
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("Failed to parse manifest: " + manifestFile, failure);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Manifest must be a JSON object");
        }
        requireStringField(root, "batchId", manifestFile);
        requireStringField(root, "sinkId", manifestFile);
        requireField(root, "generatedAt", manifestFile);
        requireStringField(root, "cleanupPolicy", manifestFile);
        JsonNode dryRunNode = root.get("dryRun");
        if (dryRunNode == null || !dryRunNode.isBoolean()) {
            throw new IllegalArgumentException("Manifest dryRun is required and must be a boolean");
        }
        JsonNode windowNode = root.get("window");
        if (windowNode == null || !windowNode.isObject()) {
            throw new IllegalArgumentException("Manifest window is required");
        }
        JsonNode referenceDateNode = windowNode.get("referenceDate");
        if (referenceDateNode == null || !referenceDateNode.isString()
                || referenceDateNode.asString().isBlank()) {
            throw new IllegalArgumentException("Manifest window.referenceDate is required");
        }
        JsonNode itemsNode = root.get("items");
        if (itemsNode == null || !itemsNode.isArray()) {
            throw new IllegalArgumentException("Manifest items must be an array");
        }
        Manifest manifest;
        try {
            manifest = objectMapper.treeToValue(root, Manifest.class);
        } catch (RuntimeException failure) {
            throw new IllegalArgumentException("Failed to parse manifest: " + manifestFile, failure);
        }
        if (manifest == null) {
            throw new IllegalArgumentException("Manifest must not be null");
        }
        if (manifest.dryRun()) {
            throw new IllegalArgumentException("Manifest dryRun must be false");
        }
        ManifestValidator.validateStructure(base, manifest);
        for (ManifestItem item : manifest.items()) {
            validateItem(base, item);
        }
        return manifest;
    }

    private static void requireField(JsonNode root, String field, Path manifestFile) {
        JsonNode value = root.get(field);
        if (value == null || value.isNull()) {
            throw new IllegalArgumentException("Manifest " + field + " is required: " + manifestFile);
        }
    }

    private static void requireStringField(JsonNode root, String field, Path manifestFile) {
        JsonNode value = root.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            throw new IllegalArgumentException(
                    "Manifest " + field + " is required and must be non-blank: " + manifestFile);
        }
    }

    private static void validateItem(Path base, ManifestItem item) {
        Path resolved = StagedFiles.resolveExistingFile(base, item.stagedFile());
        String actualHash;
        try {
            actualHash = ManifestWriter.sha256Hex(resolved);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Failed to hash staged file: " + resolved, failure);
        }
        if (item.sha256() == null || !item.sha256().equalsIgnoreCase(actualHash)) {
            throw new IllegalArgumentException("SHA-256 mismatch for staged file: " + item.stagedFile());
        }
    }
}
