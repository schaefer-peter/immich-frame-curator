package dev.schaefer.immich.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ManifestWriterReaderTest {

    private static final Instant GENERATED_AT = Instant.parse("2026-12-22T12:00:00Z");
    private static final Instant CAPTURED_AT = Instant.parse("2025-12-22T10:00:00Z");
    private static final LocalDate CAPTURE_DATE = LocalDate.of(2025, 12, 22);
    private static final LocalDate REFERENCE_DATE = LocalDate.of(2026, 12, 22);

    @TempDir
    Path stagingDir;

    private final ManifestWriter writer = new ManifestWriter();
    private final ManifestReader reader = new ManifestReader();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void manifestIdentifiesAuraSinkAndDefaultsCleanupPolicyToReplaceTracked() {
        assertEquals("aura", Manifest.SINK_ID);
        assertEquals(CleanupPolicy.REPLACE_TRACKED, CleanupPolicy.DEFAULT);

        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                "batch-1",
                GENERATED_AT,
                Manifest.SINK_ID,
                false,
                new ManifestWindow(REFERENCE_DATE, 14, 14),
                null,
                List.of());

        assertEquals(CleanupPolicy.REPLACE_TRACKED, manifest.cleanupPolicy());
    }

    @Test
    void roundTripsManifestAndLeavesNoTemporaryFile() throws IOException {
        Path stagedFile = stagingDir.resolve("photos/winter.jpg");
        Files.createDirectories(stagedFile.getParent());
        Files.writeString(stagedFile, "image-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);
        Manifest manifest = manifest(
                "photos/winter.jpg", sha256, false, Manifest.CURRENT_SCHEMA_VERSION, CleanupPolicy.REPLACE_TRACKED);

        writer.write(stagingDir, manifest);

        assertTrue(Files.isRegularFile(stagingDir.resolve("manifest.json")));
        assertFalse(Files.exists(stagingDir.resolve("manifest.json.tmp")));
        assertEquals(manifest, reader.readAndValidate(stagingDir));
    }

    @Test
    void writerSerializesCleanupPolicyWithCanonicalValues() throws IOException {
        Path stagedFile = stagingDir.resolve("winter.jpg");
        Files.writeString(stagedFile, "image-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);

        for (CleanupPolicy policy : List.of(CleanupPolicy.REPLACE_TRACKED, CleanupPolicy.NONE)) {
            Manifest manifest = manifest(
                    "winter.jpg", sha256, false, Manifest.CURRENT_SCHEMA_VERSION, policy);

            writer.write(stagingDir, manifest);

            JsonNode root = objectMapper.readTree(stagingDir.resolve("manifest.json").toFile());
            assertEquals(policy.value(), root.get("cleanupPolicy").asString());
            assertEquals("aura", root.get("sinkId").asString());
        }
    }

    @Test
    void readerDefaultsCleanupPolicyToReplaceTrackedWhenFieldIsMissing() throws IOException {
        Path stagedFile = stagingDir.resolve("winter.jpg");
        Files.writeString(stagedFile, "image-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);
        String json = """
                {
                  "schemaVersion": 1,
                  "batchId": "batch-1",
                  "generatedAt": "2026-12-22T12:00:00Z",
                  "sinkId": "aura",
                  "dryRun": false,
                  "window": {"referenceDate": "2026-12-22", "daysBefore": 14, "daysAfter": 14},
                  "items": [{
                    "assetId": "asset-1",
                    "fileName": "winter.jpg",
                    "stagedFile": "winter.jpg",
                    "sha256": "%s",
                    "capturedAt": "2025-12-22T10:00:00Z",
                    "captureDate": "2025-12-22",
                    "width": 4000,
                    "height": 3000
                  }]
                }
                """.formatted(sha256);
        Files.writeString(stagingDir.resolve("manifest.json"), json);

        Manifest manifest = reader.readAndValidate(stagingDir);

        assertEquals(CleanupPolicy.REPLACE_TRACKED, manifest.cleanupPolicy());
    }

    @Test
    void readerRejectsUnknownCleanupPolicy() throws IOException {
        Path stagedFile = stagingDir.resolve("winter.jpg");
        Files.writeString(stagedFile, "image-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);
        String json = objectMapper.writeValueAsString(manifest(
                        "winter.jpg", sha256, false, Manifest.CURRENT_SCHEMA_VERSION, CleanupPolicy.NONE))
                .replace("\"none\"", "\"tracked-only\"");
        Files.writeString(stagingDir.resolve("manifest.json"), json);

        assertThrows(IllegalArgumentException.class, () -> reader.readAndValidate(stagingDir));
    }

    @Test
    void readerRejectsNonAuraSinkId() throws IOException {
        Path stagedFile = stagingDir.resolve("winter.jpg");
        Files.writeString(stagedFile, "image-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);
        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                "batch-1",
                GENERATED_AT,
                "local-staging",
                false,
                new ManifestWindow(REFERENCE_DATE, 14, 14),
                CleanupPolicy.NONE,
                List.of(new ManifestItem(
                        "asset-1",
                        "winter.jpg",
                        "winter.jpg",
                        sha256,
                        CAPTURED_AT,
                        CAPTURE_DATE,
                        4000,
                        3000)));
        writeManifestDirectly(manifest);

        assertThrows(IllegalArgumentException.class, () -> reader.readAndValidate(stagingDir));
    }

    @Test
    void writerRejectsNonAuraSinkIdWithoutWritingManifest() {
        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                "batch-1",
                GENERATED_AT,
                "local-staging",
                false,
                new ManifestWindow(REFERENCE_DATE, 14, 14),
                CleanupPolicy.REPLACE_TRACKED,
                List.of());

        assertThrows(IllegalArgumentException.class, () -> writer.write(stagingDir, manifest));

        assertFalse(Files.exists(stagingDir.resolve("manifest.json")));
        assertFalse(Files.exists(stagingDir.resolve("manifest.json.tmp")));
    }

    @Test
    void readerRejectsDryRunManifest() throws IOException {
        Path stagedFile = stagingDir.resolve("winter.jpg");
        Files.writeString(stagedFile, "image-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);
        Manifest manifest = manifest(
                "winter.jpg", sha256, true, Manifest.CURRENT_SCHEMA_VERSION, CleanupPolicy.REPLACE_TRACKED);
        writeManifestDirectly(manifest);

        assertThrows(IllegalArgumentException.class, () -> reader.readAndValidate(stagingDir));
    }

    @Test
    void writerRejectsDryRunWithoutWritingManifest() {
        Manifest manifest = manifest(
                "winter.jpg", "unused", true, Manifest.CURRENT_SCHEMA_VERSION, CleanupPolicy.REPLACE_TRACKED);

        assertThrows(IllegalArgumentException.class, () -> writer.write(stagingDir, manifest));

        assertFalse(Files.exists(stagingDir.resolve("manifest.json")));
        assertFalse(Files.exists(stagingDir.resolve("manifest.json.tmp")));
    }

    @Test
    void writerRejectsPathTraversalInStagedFile() {
        for (String stagedFile : List.of("../escape.jpg", "/abs/path.jpg")) {
            Manifest manifest = manifest(
                    stagedFile, "unused", false, Manifest.CURRENT_SCHEMA_VERSION, CleanupPolicy.REPLACE_TRACKED);

            assertThrows(IllegalArgumentException.class, () -> writer.write(stagingDir, manifest));
            assertFalse(Files.exists(stagingDir.resolve("manifest.json")));
            assertFalse(Files.exists(stagingDir.resolve("manifest.json.tmp")));
        }
    }

    @Test
    void readerRejectsUnsupportedSchemaVersion() throws IOException {
        Path stagedFile = stagingDir.resolve("winter.jpg");
        Files.writeString(stagedFile, "image-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);
        writeManifestDirectly(manifest(
                "winter.jpg", sha256, false, 2, CleanupPolicy.REPLACE_TRACKED));

        assertThrows(IllegalArgumentException.class, () -> reader.readAndValidate(stagingDir));
    }

    @Test
    void readerRejectsSha256MismatchAfterStagedFileChanges() throws IOException {
        Path stagedFile = stagingDir.resolve("winter.jpg");
        Files.writeString(stagedFile, "original-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);
        Manifest manifest = manifest(
                "winter.jpg", sha256, false, Manifest.CURRENT_SCHEMA_VERSION, CleanupPolicy.REPLACE_TRACKED);
        writer.write(stagingDir, manifest);
        Files.writeString(stagedFile, "changed-bytes");

        assertThrows(IllegalArgumentException.class, () -> reader.readAndValidate(stagingDir));
    }

    @Test
    void readerRejectsMissingStagedFile() throws IOException {
        Path stagedFile = stagingDir.resolve("winter.jpg");
        Files.writeString(stagedFile, "image-bytes");
        String sha256 = ManifestWriter.sha256Hex(stagedFile);
        Manifest manifest = manifest(
                "winter.jpg", sha256, false, Manifest.CURRENT_SCHEMA_VERSION, CleanupPolicy.REPLACE_TRACKED);
        writer.write(stagingDir, manifest);
        Files.delete(stagedFile);

        assertThrows(IllegalArgumentException.class, () -> reader.readAndValidate(stagingDir));
    }

    @Test
    void readerRejectsPathTraversalInCraftedManifest() throws IOException {
        for (String stagedFile : List.of("../escape.jpg", "/abs/path.jpg")) {
            writeManifestDirectly(manifest(
                    stagedFile, "deadbeef", false, Manifest.CURRENT_SCHEMA_VERSION, CleanupPolicy.REPLACE_TRACKED));

            assertThrows(IllegalArgumentException.class, () -> reader.readAndValidate(stagingDir));
        }
    }

    private void writeManifestDirectly(Manifest manifest) {
        Path manifestFile = stagingDir.resolve("manifest.json");
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(manifestFile.toFile(), manifest);
    }

    private static Manifest manifest(
            String stagedFile,
            String sha256,
            boolean dryRun,
            int schemaVersion,
            CleanupPolicy cleanupPolicy) {
        return new Manifest(
                schemaVersion,
                "batch-1",
                GENERATED_AT,
                Manifest.SINK_ID,
                dryRun,
                new ManifestWindow(REFERENCE_DATE, 14, 14),
                cleanupPolicy,
                List.of(new ManifestItem(
                        "asset-1",
                        "winter.jpg",
                        stagedFile,
                        sha256,
                        CAPTURED_AT,
                        CAPTURE_DATE,
                        4000,
                        3000)));
    }
}
