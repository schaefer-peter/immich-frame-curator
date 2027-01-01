package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.sidecar.adapters.upload.ManualExportUploadAdapter;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ManualExportUploadAdapterTest {

    private static final Instant GENERATED_AT = Instant.parse("2026-12-22T12:00:00Z");
    private static final Instant CAPTURED_AT = Instant.parse("2025-12-22T10:00:00Z");
    private static final LocalDate CAPTURE_DATE = LocalDate.of(2025, 12, 22);
    private static final LocalDate REFERENCE_DATE = LocalDate.of(2026, 12, 22);

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void writesPreparedJpegAndBatchResultFileWithNullSinkAssetId() throws IOException {
        Path exportDir = tempDir.resolve("export");
        ManualExportUploadAdapter adapter = new ManualExportUploadAdapter(exportDir);
        byte[] jpeg = TestImages.jpeg(TestImages.gradient(32, 24), 0.9f);
        PreparedImage image = new PreparedImage(jpeg, "image/jpeg", 32, 24);
        UploadRequest request = request("batch-1", "asset-a", "local-a", "asset-a.jpg", image);

        UploadOutcome outcome = adapter.upload(request);

        assertEquals("manual-export", adapter.adapterName());
        assertEquals(ItemStatus.UPLOADED, outcome.status());
        assertNull(outcome.sinkAssetId());
        assertNull(outcome.error());
        assertEquals(1, outcome.attempts());

        Path batchDir = exportDir.resolve("batch-1");
        Path exportedJpeg = batchDir.resolve("asset-a-local-a.jpg");
        assertTrue(Files.isRegularFile(exportedJpeg));
        assertArrayEquals(jpeg, Files.readAllBytes(exportedJpeg));
        Path resultFile = batchDir.resolve("result.json");
        assertTrue(Files.isRegularFile(resultFile));
        assertEquals(
                List.of("batch-1/asset-a-local-a.jpg", "batch-1/result.json"), relativeNames(exportDir));

        JsonNode root = objectMapper.readTree(resultFile.toFile());
        assertEquals(1, root.get("schemaVersion").asInt());
        assertEquals("batch-1", root.get("batchId").asString());
        JsonNode item = root.get("items").get(0);
        assertEquals("asset-a", item.get("assetId").asString());
        assertEquals("local-a", item.get("localIdentifier").asString());
        assertEquals("asset-a-local-a.jpg", item.get("exportedFile").asString());
        assertEquals("image/jpeg", item.get("contentType").asString());
        assertEquals(32, item.get("width").asInt());
        assertEquals(24, item.get("height").asInt());
        assertEquals(jpeg.length, item.get("sizeBytes").asInt());
        assertEquals(CAPTURED_AT.toString(), item.get("capturedAt").asString());

        CleanupOutcome cleanup = adapter.cleanup(
                new CleanupRequest("aura", List.of(new CleanupAsset("sink-1", "local-1"))));
        assertTrue(cleanup.success());
        assertTrue(cleanup.removedSinkAssetIds().isEmpty());
        assertTrue(cleanup.failedSinkAssetIds().isEmpty());
        assertNull(cleanup.error());
    }

    @Test
    void writesExportedImagesAndResultFileWithOperatorReadablePermissions() throws IOException {
        assumeTrue(Files.getFileStore(tempDir).supportsFileAttributeView("posix"));
        Path exportDir = tempDir.resolve("export");
        ManualExportUploadAdapter adapter = new ManualExportUploadAdapter(exportDir);
        PreparedImage image = new PreparedImage(
                TestImages.jpeg(TestImages.gradient(8, 8), 0.9f), "image/jpeg", 8, 8);

        UploadOutcome outcome = adapter.upload(request("batch-1", "asset-a", "local-a", "a.jpg", image));

        assertEquals(ItemStatus.UPLOADED, outcome.status());
        Path batchDir = exportDir.resolve("batch-1");
        assertEquals(
                "rw-r--r--",
                PosixFilePermissions.toString(Files.getPosixFilePermissions(batchDir.resolve("result.json"))));
        try (var files = Files.list(batchDir)) {
            List<Path> jpegs = files.filter(path -> path.getFileName().toString().endsWith(".jpg"))
                    .toList();
            assertEquals(1, jpegs.size());
            assertEquals(
                    "rw-r--r--",
                    PosixFilePermissions.toString(Files.getPosixFilePermissions(jpegs.get(0))));
        }
    }

    @Test
    void usesSafeCollisionFreeNamesAndNeverEscapesExportDirectory() throws IOException {
        Path exportDir = tempDir.resolve("export");
        ManualExportUploadAdapter adapter = new ManualExportUploadAdapter(exportDir);
        PreparedImage image = new PreparedImage(
                TestImages.jpeg(TestImages.gradient(8, 8), 0.9f), "image/jpeg", 8, 8);

        UploadOutcome first = adapter.upload(request(
                "../escape/batch", "a/b", "local:1", "a.jpg", image));
        UploadOutcome second = adapter.upload(request(
                "../escape/batch", "a_b", "local:2", "b.jpg", image));

        assertEquals(ItemStatus.UPLOADED, first.status());
        assertEquals(ItemStatus.UPLOADED, second.status());
        assertFalse(Files.exists(tempDir.resolve("escape")));
        List<Path> files = regularFiles(exportDir);
        assertEquals(3, files.size());
        for (Path file : files) {
            assertTrue(file.startsWith(exportDir), file.toString());
        }
        long jpegCount = files.stream()
                .filter(path -> path.getFileName().toString().endsWith(".jpg"))
                .count();
        assertEquals(2, jpegCount);
        Path resultFile = files.stream()
                .filter(path -> path.getFileName().toString().equals("result.json"))
                .findFirst()
                .orElseThrow();
        JsonNode root = objectMapper.readTree(resultFile.toFile());
        assertEquals(2, root.get("items").size());
    }

    @Test
    void repeatedRunsOverwriteSafelyAndMergeResultItems() throws IOException {
        Path exportDir = tempDir.resolve("export");
        ManualExportUploadAdapter adapter = new ManualExportUploadAdapter(exportDir);
        byte[] jpeg = TestImages.jpeg(TestImages.gradient(16, 12), 0.9f);
        PreparedImage image = new PreparedImage(jpeg, "image/jpeg", 16, 12);
        UploadRequest first = request("batch-1", "asset-a", "local-a", "a.jpg", image);
        UploadRequest second = request("batch-1", "asset-b", "local-b", "b.jpg", image);

        adapter.upload(first);
        Path resultFile = exportDir.resolve("batch-1/result.json");
        byte[] afterFirst = Files.readAllBytes(resultFile);
        adapter.upload(first);
        assertArrayEquals(afterFirst, Files.readAllBytes(resultFile));
        assertArrayEquals(jpeg, Files.readAllBytes(exportDir.resolve("batch-1/asset-a-local-a.jpg")));

        adapter.upload(second);
        adapter.upload(second);

        JsonNode root = objectMapper.readTree(resultFile.toFile());
        assertEquals(2, root.get("items").size());
        assertEquals("asset-a", root.get("items").get(0).get("assetId").asString());
        assertEquals("asset-b", root.get("items").get(1).get("assetId").asString());
        assertEquals(
                List.of(
                        "batch-1/asset-a-local-a.jpg",
                        "batch-1/asset-b-local-b.jpg",
                        "batch-1/result.json"),
                relativeNames(exportDir));
        assertTrue(regularFiles(exportDir).stream().noneMatch(path -> path.getFileName().toString().endsWith(".tmp")));
    }

    @Test
    void reportsFailureWhenExportDirectoryCannotBeUsed() throws IOException {
        Path exportDir = tempDir.resolve("export-not-directory");
        Files.writeString(exportDir, "occupied");
        ManualExportUploadAdapter adapter = new ManualExportUploadAdapter(exportDir);
        PreparedImage image = new PreparedImage(
                TestImages.jpeg(TestImages.gradient(8, 8), 0.9f), "image/jpeg", 8, 8);

        UploadOutcome outcome = adapter.upload(request("batch-1", "asset-a", "local-a", "a.jpg", image));

        assertEquals(ItemStatus.FAILED, outcome.status());
        assertNull(outcome.sinkAssetId());
        assertNotNull(outcome.error());
        assertTrue(outcome.error().toLowerCase().contains("export"), outcome.error());
    }

    private static UploadRequest request(
            String batchId,
            String assetId,
            String localIdentifier,
            String fileName,
            PreparedImage image) {
        ManifestItem item = new ManifestItem(
                assetId,
                fileName,
                "batches/" + batchId + "/" + assetId,
                "sha",
                CAPTURED_AT,
                CAPTURE_DATE,
                image.width(),
                image.height());
        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                batchId,
                GENERATED_AT,
                Manifest.SINK_ID,
                false,
                new ManifestWindow(REFERENCE_DATE, 14, 14),
                CleanupPolicy.REPLACE_TRACKED,
                List.of(item));
        return new UploadRequest(manifest, item, localIdentifier, image);
    }

    private static List<String> relativeNames(Path exportDir) throws IOException {
        return regularFiles(exportDir).stream()
                .map(path -> exportDir.relativize(path).toString())
                .sorted()
                .toList();
    }

    private static List<Path> regularFiles(Path directory) throws IOException {
        try (var paths = Files.walk(directory)) {
            return paths.filter(Files::isRegularFile).sorted().toList();
        }
    }
}
