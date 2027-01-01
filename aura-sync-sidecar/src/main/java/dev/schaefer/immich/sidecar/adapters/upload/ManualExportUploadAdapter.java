package dev.schaefer.immich.sidecar.adapters.upload;

import dev.schaefer.immich.sidecar.adapters.fs.AtomicFiles;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.ObjectMapper;

/**
 * Explicit fallback upload adapter that exports prepared JPEGs and an export result file for manual
 * upload to Aura. Manual export does not upload to Aura, so uploaded items report a null
 * sinkAssetId. Sidecar state therefore does not track exported files as remote Aura assets and
 * cleanup is a no-op; the export result file records the exported file names instead.
 */
public final class ManualExportUploadAdapter implements UploadPort {

    public static final String NAME = "manual-export";
    public static final String RESULT_FILE = "result.json";
    public static final int RESULT_SCHEMA_VERSION = 1;

    private static final int MAX_SEGMENT_LENGTH = 100;
    private static final int HASH_LENGTH = 12;

    private final Path exportDir;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ManualExportUploadAdapter(Path exportDir) {
        this.exportDir = Objects.requireNonNull(exportDir, "exportDir").toAbsolutePath().normalize();
    }

    @Override
    public String adapterName() {
        return NAME;
    }

    @Override
    public UploadOutcome upload(UploadRequest request) {
        Objects.requireNonNull(request, "request");
        try {
            PreparedImage image = request.image();
            if (!"image/jpeg".equals(image.contentType())) {
                throw new IllegalArgumentException(
                        "Manual export requires an image/jpeg prepared image, got: " + image.contentType());
            }
            String batchId = request.batchId();
            Path batchDir = exportDir.resolve(safeSegment(batchId)).normalize();
            if (!batchDir.startsWith(exportDir) || batchDir.equals(exportDir)) {
                throw new IllegalArgumentException("Unsafe batchId for export: " + batchId);
            }
            String fileName =
                    safeSegment(request.item().assetId()) + "-" + safeSegment(request.localIdentifier()) + ".jpg";
            Path target = batchDir.resolve(fileName).normalize();
            if (!target.startsWith(batchDir)) {
                throw new IllegalArgumentException("Unsafe export file name: " + fileName);
            }
            Path resultFile = batchDir.resolve(RESULT_FILE);
            ManualExportResult existing = readExistingResult(resultFile, batchId);
            byte[] jpegBytes = image.bytes();
            ManualExportItem exported = new ManualExportItem(
                    request.item().assetId(),
                    request.localIdentifier(),
                    fileName,
                    image.contentType(),
                    image.width(),
                    image.height(),
                    jpegBytes.length,
                    request.item().capturedAt());
            Map<String, ManualExportItem> merged = new LinkedHashMap<>();
            for (ManualExportItem item : existing.items()) {
                merged.put(mergeKey(item), item);
            }
            merged.put(mergeKey(exported), exported);
            ManualExportResult result = new ManualExportResult(
                    RESULT_SCHEMA_VERSION, batchId, List.copyOf(merged.values()));
            AtomicFiles.writeBytes(target, jpegBytes);
            AtomicFiles.writeJson(resultFile, result, objectMapper);
            return UploadOutcome.uploaded(null);
        } catch (IOException | RuntimeException failure) {
            return UploadOutcome.failed("Manual export failed: " + errorMessage(failure));
        }
    }

    @Override
    public CleanupOutcome cleanup(CleanupRequest request) {
        Objects.requireNonNull(request, "request");
        return CleanupOutcome.success(Set.of());
    }

    private ManualExportResult readExistingResult(Path resultFile, String batchId) {
        if (!Files.isRegularFile(resultFile)) {
            return new ManualExportResult(RESULT_SCHEMA_VERSION, batchId, List.of());
        }
        try {
            ManualExportResult existing = objectMapper.readValue(resultFile.toFile(), ManualExportResult.class);
            if (existing == null) {
                throw new IllegalStateException("Export result must not be null: " + resultFile);
            }
            if (existing.schemaVersion() != RESULT_SCHEMA_VERSION) {
                throw new IllegalStateException(
                        "Unsupported export result schemaVersion: " + existing.schemaVersion());
            }
            if (!batchId.equals(existing.batchId())) {
                throw new IllegalStateException(
                        "Export result batchId mismatch: expected " + batchId + ", got " + existing.batchId());
            }
            return existing;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to read export result: " + resultFile, failure);
        }
    }

    private static String mergeKey(ManualExportItem item) {
        if (item.localIdentifier() != null && !item.localIdentifier().isBlank()) {
            return item.localIdentifier();
        }
        return String.valueOf(item.assetId());
    }

    private static String safeSegment(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Export name segment must not be blank");
        }
        String sanitized = value.replaceAll("[^A-Za-z0-9._-]", "_");
        while (sanitized.startsWith(".")) {
            sanitized = "_" + sanitized.substring(1);
        }
        if (sanitized.isEmpty()) {
            sanitized = "_";
        }
        boolean changed = !sanitized.equals(value);
        if (sanitized.length() > MAX_SEGMENT_LENGTH) {
            sanitized = sanitized.substring(0, MAX_SEGMENT_LENGTH);
            changed = true;
        }
        if (changed) {
            sanitized = sanitized + "-" + shortHash(value);
        }
        return sanitized;
    }

    private static String shortHash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String hex = HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
            return hex.substring(0, HASH_LENGTH);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String errorMessage(Exception failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    public record ManualExportResult(
            int schemaVersion,
            String batchId,
            List<ManualExportItem> items) {

        public ManualExportResult {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record ManualExportItem(
            String assetId,
            String localIdentifier,
            String exportedFile,
            String contentType,
            int width,
            int height,
            int sizeBytes,
            Instant capturedAt) {
    }
}
