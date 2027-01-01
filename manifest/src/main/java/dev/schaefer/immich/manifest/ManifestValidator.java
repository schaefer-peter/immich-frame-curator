package dev.schaefer.immich.manifest;

import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

final class ManifestValidator {

    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-fA-F]{64}");

    private ManifestValidator() {
    }

    static void validateStructure(Path stagingDirectory, Manifest manifest) {
        if (manifest == null) {
            throw new IllegalArgumentException("Manifest must not be null");
        }
        if (manifest.schemaVersion() != Manifest.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                    "Unsupported manifest schemaVersion: " + manifest.schemaVersion());
        }
        BatchIds.requireSafe(manifest.batchId());
        if (manifest.generatedAt() == null) {
            throw new IllegalArgumentException("Manifest generatedAt is required");
        }
        if (manifest.sinkId() == null || manifest.sinkId().isBlank()) {
            throw new IllegalArgumentException("Manifest sinkId must not be blank");
        }
        if (!Manifest.SINK_ID.equals(manifest.sinkId())) {
            throw new IllegalArgumentException(
                    "Unsupported manifest sinkId: " + manifest.sinkId()
                            + " (expected " + Manifest.SINK_ID + ")");
        }
        if (manifest.cleanupPolicy() == null) {
            throw new IllegalArgumentException("Manifest cleanupPolicy must not be null");
        }
        ManifestWindow window = manifest.window();
        if (window == null) {
            throw new IllegalArgumentException("Manifest window is required");
        }
        if (window.referenceDate() == null) {
            throw new IllegalArgumentException("Manifest window.referenceDate is required");
        }
        if (window.daysBefore() < 0) {
            throw new IllegalArgumentException("Manifest window.daysBefore must not be negative");
        }
        if (window.daysAfter() < 0) {
            throw new IllegalArgumentException("Manifest window.daysAfter must not be negative");
        }
        List<ManifestItem> items = manifest.items();
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("Manifest items must not be empty");
        }
        for (ManifestItem item : items) {
            validateItemStructure(stagingDirectory, item);
        }
    }

    private static void validateItemStructure(Path stagingDirectory, ManifestItem item) {
        if (item == null) {
            throw new IllegalArgumentException("Manifest item must not be null");
        }
        if (item.assetId() == null || item.assetId().isBlank()) {
            throw new IllegalArgumentException("Manifest item assetId must not be blank");
        }
        if (item.fileName() == null || item.fileName().isBlank()) {
            throw new IllegalArgumentException("Manifest item fileName must not be blank");
        }
        StagedFiles.resolveRelative(stagingDirectory, item.stagedFile());
        if (item.sha256() == null || !SHA256_HEX.matcher(item.sha256()).matches()) {
            throw new IllegalArgumentException(
                    "Manifest item sha256 must be a 64-character hexadecimal SHA-256 hash");
        }
        if (item.capturedAt() == null) {
            throw new IllegalArgumentException("Manifest item capturedAt is required");
        }
        if (item.captureDate() == null) {
            throw new IllegalArgumentException("Manifest item captureDate is required");
        }
        if (item.width() == null || item.width() <= 0) {
            throw new IllegalArgumentException("Manifest item width must be positive");
        }
        if (item.height() == null || item.height() <= 0) {
            throw new IllegalArgumentException("Manifest item height must be positive");
        }
    }
}
