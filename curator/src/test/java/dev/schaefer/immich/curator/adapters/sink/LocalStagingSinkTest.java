package dev.schaefer.immich.curator.adapters.sink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.domain.FrameAsset;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.FrameUpload;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.manifest.ManifestWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class LocalStagingSinkTest {

    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
    private static final Instant CAPTURED_AT = Instant.parse("2025-12-21T10:00:00Z");
    private static final LocalDate CAPTURE_DATE = LocalDate.of(2025, 12, 21);
    private static final ManifestWindow WINDOW =
            new ManifestWindow(LocalDate.of(2026, 12, 21), 14, 14);

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ManifestReader manifestReader = new ManifestReader();

    @Test
    void dryRunDoesNotDownloadStageOrWriteManifest() {
        Path stagingDirectory = tempDir.resolve("staging");
        FakeAssetSource source = new FakeAssetSource(Map.of("asset-a", bytes("image-a")), Set.of());
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        FrameBatch batch = new FrameBatch(
                "batch-42", List.of(asset("asset-a", "winter.jpg")), NOW, WINDOW);
        List<FrameUpload> uploads = new ArrayList<>();

        FrameSyncResult result = sink.sync(batch, true, uploads::add);

        assertTrue(result.dryRun());
        assertFalse(result.applied());
        assertEquals(List.of("asset-a"), result.assetIds());
        assertTrue(uploads.isEmpty());
        assertTrue(source.downloadCalls.isEmpty());
        assertFalse(Files.exists(stagingDirectory));
        assertEquals(Optional.empty(), sink.findSinkAssetId("asset-a"));
    }

    @Test
    void stagesDownloadedOriginalsInBatchScopedDirectoryAndWritesValidManifest() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        byte[] imageBytes = bytes("image-a");
        FakeAssetSource source = new FakeAssetSource(Map.of("asset-a", imageBytes), Set.of());
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        FrameBatch batch = new FrameBatch(
                "batch-42",
                List.of(new FrameAsset(
                        "asset-a", "Winter Photo.JPG", CAPTURED_AT, 4000, 3000, CAPTURE_DATE)),
                NOW,
                WINDOW);
        List<FrameUpload> uploads = new ArrayList<>();

        FrameSyncResult result = sink.sync(batch, false, uploads::add);

        assertTrue(result.applied());
        assertFalse(result.dryRun());
        assertEquals(LocalStagingSink.ID, result.sinkId());
        assertEquals(List.of("asset-a"), result.assetIds());
        assertTrue(result.sinkAssetIds().isEmpty());
        assertTrue(uploads.isEmpty());
        assertEquals(List.of("asset-a"), source.downloadCalls);
        assertEquals(Optional.empty(), sink.findSinkAssetId("asset-a"));

        Path stagedFile = stagingDirectory.resolve("batches/batch-42/asset-a.jpg");
        assertTrue(Files.isRegularFile(stagedFile));
        assertEquals("image-a", Files.readString(stagedFile));
        assertFalse(Files.exists(stagingDirectory.resolve("manifest.json.tmp")));

        Manifest manifest = manifestReader.readAndValidate(stagingDirectory);
        assertEquals(Manifest.CURRENT_SCHEMA_VERSION, manifest.schemaVersion());
        assertEquals("batch-42", manifest.batchId());
        assertEquals(NOW, manifest.generatedAt());
        assertEquals(Manifest.SINK_ID, manifest.sinkId());
        assertFalse(manifest.dryRun());
        assertEquals(WINDOW, manifest.window());
        assertEquals(CleanupPolicy.REPLACE_TRACKED, manifest.cleanupPolicy());
        assertEquals(1, manifest.items().size());
        ManifestItem item = manifest.items().get(0);
        assertEquals("asset-a", item.assetId());
        assertEquals("Winter Photo.JPG", item.fileName());
        assertEquals("batches/batch-42/asset-a.jpg", item.stagedFile());
        assertFalse(item.stagedFile().startsWith("/"));
        assertFalse(item.stagedFile().contains(".."));
        assertEquals(ManifestWriter.sha256Hex(stagedFile), item.sha256());
        assertEquals(CAPTURED_AT, item.capturedAt());
        assertEquals(CAPTURE_DATE, item.captureDate());
        assertEquals(4000, item.width());
        assertEquals(3000, item.height());
    }

    @Test
    void writesConfiguredCleanupPolicyIntoManifest() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        FakeAssetSource source = new FakeAssetSource(Map.of("asset-a", bytes("image-a")), Set.of());
        LocalStagingSink sink = new LocalStagingSink(
                stagingDirectory, objectMapper, source, CleanupPolicy.NONE);
        FrameBatch batch = new FrameBatch(
                "batch-none", List.of(asset("asset-a", "a.jpg")), NOW, WINDOW);

        sink.sync(batch, false, upload -> {
        });

        Manifest manifest = manifestReader.readAndValidate(stagingDirectory);
        assertEquals(CleanupPolicy.NONE, manifest.cleanupPolicy());
    }

    @Test
    void rejectsInvalidCleanupPolicyConfiguration() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> LocalStagingSink.cleanupPolicy("tracked-only"));
        assertTrue(failure.getMessage().contains("CURATOR_CLEANUP_POLICY"), failure.getMessage());
        assertTrue(failure.getMessage().contains("replace-tracked"), failure.getMessage());
        assertTrue(failure.getMessage().contains("none"), failure.getMessage());
    }

    @Test
    void stagesEachBatchInItsOwnDirectoryWithoutOverwritingPreviousBatch() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        FakeAssetSource source = new FakeAssetSource(
                Map.of("asset-a", bytes("first"), "asset-b", bytes("second")), Set.of());
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);

        sink.sync(new FrameBatch(
                "batch-1", List.of(asset("asset-a", "a.jpg")), NOW, WINDOW), false, upload -> {
                });
        sink.sync(new FrameBatch(
                "batch-2", List.of(asset("asset-b", "b.jpg")), NOW, WINDOW), false, upload -> {
                });

        assertEquals("first", Files.readString(stagingDirectory.resolve("batches/batch-1/asset-a.jpg")));
        assertEquals("second", Files.readString(stagingDirectory.resolve("batches/batch-2/asset-b.jpg")));
        Manifest manifest = manifestReader.readAndValidate(stagingDirectory);
        assertEquals("batch-2", manifest.batchId());
        assertEquals(
                List.of("batches/batch-2/asset-b.jpg"),
                manifest.items().stream().map(ManifestItem::stagedFile).toList());
    }

    @Test
    void sanitizesStagedFilenamesAndResolvesCollisions() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        FakeAssetSource source = new FakeAssetSource(
                Map.of(
                        "a/b", bytes("slash"),
                        "a?b", bytes("question"),
                        "../escape", bytes("escape")),
                Set.of());
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        FrameBatch batch = new FrameBatch(
                "collision-batch",
                List.of(
                        new FrameAsset("a/b", "../../evil.JPG", CAPTURED_AT, 4000, 3000, CAPTURE_DATE),
                        new FrameAsset("a?b", "../../other.jpg", CAPTURED_AT, 4000, 3000, CAPTURE_DATE),
                        new FrameAsset("../escape", "noextension", CAPTURED_AT, 4000, 3000, CAPTURE_DATE)),
                NOW,
                WINDOW);

        FrameSyncResult result = sink.sync(batch, false, upload -> {
        });

        assertEquals(List.of("a/b", "a?b", "../escape"), result.assetIds());
        Manifest manifest = manifestReader.readAndValidate(stagingDirectory);
        List<String> stagedFiles = manifest.items().stream()
                .map(ManifestItem::stagedFile)
                .toList();
        assertEquals(
                List.of(
                        "batches/collision-batch/a_b.jpg",
                        "batches/collision-batch/a_b-2.jpg",
                        "batches/collision-batch/escape.bin"),
                stagedFiles);
        assertEquals(3, new HashSet<>(stagedFiles).size());
        for (String stagedFile : stagedFiles) {
            assertFalse(stagedFile.startsWith("/"));
            assertFalse(stagedFile.contains(".."));
            Path fileName = Path.of(stagedFile).getFileName();
            assertFalse(fileName.toString().contains(".."));
            assertFalse(fileName.toString().contains("/"));
            assertTrue(Files.isRegularFile(stagingDirectory.resolve(stagedFile)));
        }
        assertEquals(
                List.of("../../evil.JPG", "../../other.jpg", "noextension"),
                manifest.items().stream().map(ManifestItem::fileName).toList());
        assertEquals(
                "slash",
                Files.readString(stagingDirectory.resolve("batches/collision-batch/a_b.jpg")));
        assertEquals(
                "question",
                Files.readString(stagingDirectory.resolve("batches/collision-batch/a_b-2.jpg")));
        assertEquals(
                "escape",
                Files.readString(stagingDirectory.resolve("batches/collision-batch/escape.bin")));
    }

    @Test
    void skipsFailedAssetsAndContinuesStagingRemainingSelection() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        FakeAssetSource source = new FakeAssetSource(
                Map.of("asset-good", bytes("good")), Set.of("asset-throws"));
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        FrameBatch batch = new FrameBatch(
                "partial-batch",
                List.of(
                        asset("asset-missing", "missing.jpg"),
                        asset("asset-throws", "throws.jpg"),
                        asset("asset-good", "good.jpg")),
                NOW,
                WINDOW);

        FrameSyncResult result = sink.sync(batch, false, upload -> {
        });

        assertTrue(result.applied());
        assertEquals(List.of("asset-good"), result.assetIds());
        Manifest manifest = manifestReader.readAndValidate(stagingDirectory);
        assertEquals(
                List.of("asset-good"),
                manifest.items().stream().map(ManifestItem::assetId).toList());
        assertTrue(Files.isRegularFile(stagingDirectory.resolve("batches/partial-batch/asset-good.jpg")));
        assertFalse(Files.exists(stagingDirectory.resolve("batches/partial-batch/asset-missing.jpg")));
        assertFalse(Files.exists(stagingDirectory.resolve("batches/partial-batch/asset-throws.jpg")));
    }

    @Test
    void skipsAssetsWithUnknownOrNonPositiveDimensionsBeforeDownloading() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        FakeAssetSource source = new FakeAssetSource(
                Map.of(
                        "asset-zero", bytes("zero"),
                        "asset-null", bytes("null"),
                        "asset-good", bytes("good")),
                Set.of());
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        FrameBatch batch = new FrameBatch(
                "dimension-batch",
                List.of(
                        new FrameAsset("asset-zero", "zero.jpg", CAPTURED_AT, 0, 3000, CAPTURE_DATE),
                        new FrameAsset("asset-null", "null.jpg", CAPTURED_AT, null, null, CAPTURE_DATE),
                        asset("asset-good", "good.jpg")),
                NOW,
                WINDOW);

        FrameSyncResult result = sink.sync(batch, false, upload -> {
        });

        assertTrue(result.applied());
        assertEquals(List.of("asset-good"), result.assetIds());
        assertEquals(List.of("asset-good"), source.downloadCalls);
        Manifest manifest = manifestReader.readAndValidate(stagingDirectory);
        assertEquals(
                List.of("asset-good"),
                manifest.items().stream().map(ManifestItem::assetId).toList());
        assertFalse(Files.exists(stagingDirectory.resolve("batches/dimension-batch/asset-zero.jpg")));
        assertFalse(Files.exists(stagingDirectory.resolve("batches/dimension-batch/asset-null.jpg")));
    }

    @Test
    void failsWithoutWritingOrReplacingManifestWhenNoAssetCanBeStaged() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        Files.createDirectories(stagingDirectory);
        Path manifestFile = stagingDirectory.resolve("manifest.json");
        Files.writeString(manifestFile, "existing-manifest");
        FakeAssetSource source = new FakeAssetSource(Map.of(), Set.of());
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        FrameBatch batch = new FrameBatch(
                "all-failed",
                List.of(asset("asset-a", "a.jpg"), asset("asset-b", "b.jpg")),
                NOW,
                WINDOW);

        assertThrows(
                IllegalStateException.class,
                () -> sink.sync(batch, false, upload -> {
                }));

        assertEquals("existing-manifest", Files.readString(manifestFile));
        assertFalse(Files.exists(stagingDirectory.resolve("manifest.json.tmp")));
        assertFalse(Files.exists(stagingDirectory.resolve("batches")));
    }

    @Test
    void cleanupDoesNotDeleteStagedContentWithoutConfirmedSinkIds() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        FakeAssetSource source = new FakeAssetSource(Map.of("asset-a", bytes("image-a")), Set.of());
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        FrameBatch batch = new FrameBatch(
                "batch-1", List.of(asset("asset-a", "a.jpg")), NOW, WINDOW);
        sink.sync(batch, false, upload -> {
        });

        FrameCleanupResult result = sink.cleanup(Set.of("asset-a"), false);

        assertTrue(result.applied());
        assertEquals(List.of(), result.removedAssetIds());
        assertTrue(Files.isRegularFile(stagingDirectory.resolve("batches/batch-1/asset-a.jpg")));
        assertTrue(Files.isRegularFile(stagingDirectory.resolve("manifest.json")));
    }

    private static FrameAsset asset(String id, String fileName) {
        return new FrameAsset(id, fileName, CAPTURED_AT, 4000, 3000, CAPTURE_DATE);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static final class FakeAssetSource implements ImmichAssetSource {

        private final Map<String, byte[]> bytesById;
        private final Set<String> throwingIds;
        private final List<String> downloadCalls = new ArrayList<>();

        private FakeAssetSource(Map<String, byte[]> bytesById, Set<String> throwingIds) {
            this.bytesById = new LinkedHashMap<>(bytesById);
            this.throwingIds = Set.copyOf(throwingIds);
        }

        @Override
        public List<ImmichAsset> fetchAssets() {
            return List.of();
        }

        @Override
        public Optional<byte[]> downloadOriginal(String assetId) {
            downloadCalls.add(assetId);
            if (throwingIds.contains(assetId)) {
                throw new IllegalStateException("Simulated download failure for " + assetId);
            }
            byte[] content = bytesById.get(assetId);
            return content == null ? Optional.empty() : Optional.of(content.clone());
        }
    }
}
