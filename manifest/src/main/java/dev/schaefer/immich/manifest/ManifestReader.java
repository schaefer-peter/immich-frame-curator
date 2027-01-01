package dev.schaefer.immich.manifest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class ManifestReader {

    private static final String MANIFEST_FILE = "manifest.json";

    private final ObjectMapper objectMapper;

    @Inject
    public ManifestReader(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    public ManifestReader() {
        this(new ObjectMapper());
    }

    public Manifest readAndValidate(Path stagingDir) {
        if (stagingDir == null) {
            throw new IllegalArgumentException("stagingDir must not be null");
        }
        Path base = stagingDir.toAbsolutePath().normalize();
        Path manifestFile = base.resolve(MANIFEST_FILE);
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
        if (manifest.schemaVersion() != Manifest.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                    "Unsupported manifest schemaVersion: " + manifest.schemaVersion());
        }
        if (isBlank(manifest.batchId())) {
            throw new IllegalArgumentException("Manifest batchId must not be blank");
        }
        if (isBlank(manifest.sinkId())) {
            throw new IllegalArgumentException("Manifest sinkId must not be blank");
        }
        if (!Manifest.SINK_ID.equals(manifest.sinkId())) {
            throw new IllegalArgumentException(
                    "Unsupported manifest sinkId: " + manifest.sinkId() + " (expected " + Manifest.SINK_ID + ")");
        }
        if (manifest.dryRun()) {
            throw new IllegalArgumentException("Manifest dryRun must be false");
        }
        if (manifest.cleanupPolicy() == null) {
            throw new IllegalArgumentException("Manifest cleanupPolicy must not be null");
        }
        if (manifest.items() == null) {
            throw new IllegalArgumentException("Manifest items must not be null");
        }
        for (ManifestItem item : manifest.items()) {
            validateItem(base, item);
        }
        return manifest;
    }

    private static void validateItem(Path base, ManifestItem item) {
        if (item == null) {
            throw new IllegalArgumentException("Manifest item must not be null");
        }
        String stagedFile = item.stagedFile();
        if (stagedFile == null || stagedFile.isBlank()) {
            throw new IllegalArgumentException("Manifest item stagedFile must not be blank");
        }
        if (stagedFile.contains("..")) {
            throw new IllegalArgumentException(
                    "Manifest item stagedFile must not contain '..': " + stagedFile);
        }
        Path relative;
        try {
            relative = Path.of(stagedFile);
        } catch (InvalidPathException failure) {
            throw new IllegalArgumentException("Invalid stagedFile: " + stagedFile, failure);
        }
        if (relative.isAbsolute()) {
            throw new IllegalArgumentException("Manifest item stagedFile must be relative: " + stagedFile);
        }
        Path resolved = base.resolve(relative).normalize();
        if (!resolved.startsWith(base)) {
            throw new IllegalArgumentException(
                    "Manifest item stagedFile resolves outside staging directory: " + stagedFile);
        }
        if (!Files.isRegularFile(resolved)) {
            throw new IllegalArgumentException(
                    "Staged file does not exist or is not a regular file: " + resolved);
        }
        String actualHash;
        try {
            actualHash = ManifestWriter.sha256Hex(resolved);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Failed to hash staged file: " + resolved, failure);
        }
        if (item.sha256() == null || !item.sha256().equalsIgnoreCase(actualHash)) {
            throw new IllegalArgumentException("SHA-256 mismatch for staged file: " + stagedFile);
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
