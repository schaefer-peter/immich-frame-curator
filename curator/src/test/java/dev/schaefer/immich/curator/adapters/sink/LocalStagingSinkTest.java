package dev.schaefer.immich.curator.adapters.sink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.domain.FrameAsset;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.FrameUpload;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class LocalStagingSinkTest {

    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void dryRunDoesNotCreateStagingDirectoryManifestOrReportUploads() {
        Path stagingDirectory = tempDir.resolve("staging");
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper);
        FrameBatch batch = new FrameBatch(
                List.of(new FrameAsset("asset-a", "winter.jpg", NOW)), NOW);
        List<FrameUpload> uploads = new ArrayList<>();

        FrameSyncResult result = sink.sync(batch, true, uploads::add);

        assertTrue(result.dryRun());
        assertFalse(result.applied());
        assertEquals(List.of("asset-a"), result.assetIds());
        assertTrue(uploads.isEmpty());
        assertFalse(Files.exists(stagingDirectory));
        assertEquals(Optional.empty(), sink.findSinkAssetId("asset-a"));
    }

    @Test
    void liveSyncReportsEachUploadAndSupportsLookup() {
        Path stagingDirectory = tempDir.resolve("staging");
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper);
        FrameBatch batch = new FrameBatch(
                List.of(
                        new FrameAsset("asset-a", "a.jpg", NOW),
                        new FrameAsset("asset-b", "b.jpg", NOW)),
                NOW);
        List<FrameUpload> uploads = new ArrayList<>();

        FrameSyncResult result = sink.sync(batch, false, uploads::add);

        assertTrue(result.applied());
        assertEquals(
                List.of(new FrameUpload("asset-a", "asset-a"), new FrameUpload("asset-b", "asset-b")),
                uploads);
        assertEquals(Map.of("asset-a", "asset-a", "asset-b", "asset-b"), result.sinkAssetIds());
        assertEquals(Optional.of("asset-a"), sink.findSinkAssetId("asset-a"));
        assertEquals(Optional.empty(), sink.findSinkAssetId("unknown"));
    }

    @Test
    void cleanupRemovesOnlyTrackedAssetIdsAndKeepsUntrackedContent() throws IOException {
        Path stagingDirectory = tempDir.resolve("staging");
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper);
        FrameBatch batch = new FrameBatch(List.of(
                new FrameAsset("asset-a", "a.jpg", NOW),
                new FrameAsset("asset-b", "b.jpg", NOW),
                new FrameAsset("asset-c", "c.jpg", NOW)), NOW);
        sink.sync(batch, false, upload -> {
        });
        Path untrackedFile = stagingDirectory.resolve("untracked.txt");
        Files.writeString(untrackedFile, "keep me");

        FrameCleanupResult result = sink.cleanup(Set.of("asset-a"), false);

        assertTrue(result.applied());
        assertFalse(result.dryRun());
        assertEquals(List.of("asset-a"), result.removedAssetIds());
        assertTrue(Files.exists(untrackedFile));

        StagingManifest manifest = objectMapper.readValue(
                stagingDirectory.resolve("manifest.json").toFile(), StagingManifest.class);
        assertEquals(
                List.of("asset-b", "asset-c"),
                manifest.assets().stream().map(FrameAsset::assetId).toList());
    }
}
