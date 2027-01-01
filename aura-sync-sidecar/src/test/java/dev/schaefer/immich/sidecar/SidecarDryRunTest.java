package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.CleanupStatus;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.sidecar.adapters.state.FileBatchResultStore;
import dev.schaefer.immich.sidecar.adapters.state.JsonSidecarStateStore;
import dev.schaefer.immich.sidecar.adapters.upload.DryRunUploadAdapter;
import dev.schaefer.immich.sidecar.application.SidecarRunResult;
import dev.schaefer.immich.sidecar.application.SidecarRunSettings;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.domain.TrackedAsset;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SidecarDryRunTest {

    @TempDir
    Path tempDir;

    @Test
    void dryRunMarksResultSkipsStateAndCleanupAndRealAdapterStillUploadsSameBatch()
            throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-dry", List.of("asset-a", "asset-b"));
        SidecarTestSupport.seedTracked(stateDir, List.of(new TrackedAsset(
                "batch-old",
                "asset-old",
                "local-asset-old",
                "sink-old",
                Instant.parse("2026-12-20T10:00:00Z"))));
        Path stateFile = stateDir.resolve("sidecar/state.json");
        byte[] stateBefore = Files.readAllBytes(stateFile);
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 1.0);

        SidecarRunResult dryRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, new DryRunUploadAdapter());

        assertEquals(0, dryRun.exitCode());
        assertFalse(dryRun.skipped());
        BatchResult dryResult = dryRun.result();
        assertTrue(dryResult.dryRun());
        assertEquals(BatchStatus.SUCCESS, dryResult.status());
        assertEquals(CleanupStatus.SKIPPED, dryResult.cleanupStatus());
        assertNull(dryResult.cleanupError());
        assertEquals(2, dryResult.items().size());
        assertEquals(ItemStatus.UPLOADED, dryResult.items().get(0).status());
        assertNull(dryResult.items().get(0).sinkAssetId());
        assertTrue(Files.readAllBytes(stateFile).length == stateBefore.length);
        assertEquals(new String(stateBefore), Files.readString(stateFile));
        BatchResult storedDry = new FileBatchResultStore(stateDir).find("batch-dry").orElseThrow();
        assertTrue(storedDry.dryRun());

        List<String> uploadCalls = new ArrayList<>();
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort realPort = new UploadPort() {
            @Override
            public String adapterName() {
                return "fake-real";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                uploadCalls.add(request.item().assetId());
                return UploadOutcome.uploaded("sink-" + request.item().assetId());
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                cleanupRequests.add(request);
                return CleanupOutcome.success(Set.copyOf(request.assets().stream()
                        .map(CleanupAsset::sinkAssetId)
                        .toList()));
            }
        };

        SidecarRunResult realRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, realPort);

        assertEquals(0, realRun.exitCode());
        assertEquals(List.of("asset-a", "asset-b"), uploadCalls);
        assertFalse(realRun.result().dryRun());
        assertEquals(CleanupStatus.SUCCEEDED, realRun.result().cleanupStatus());
        assertEquals(1, cleanupRequests.size());
        assertEquals(
                List.of(new CleanupAsset("sink-old", "local-asset-old")),
                cleanupRequests.get(0).assets());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                List.of("sink-asset-a", "sink-asset-b"),
                state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList());
        assertEquals("batch-dry", state.lastBatchId());
        BatchResult storedReal = new FileBatchResultStore(stateDir).find("batch-dry").orElseThrow();
        assertFalse(storedReal.dryRun());
    }

    @Test
    void dryRunDoesNotOverwriteExistingRealPartialResult() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-partial-real", List.of("asset-a"));
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 1.0);
        UploadPort failingPort = new UploadPort() {
            @Override
            public String adapterName() {
                return "fake-real";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                return UploadOutcome.failed("permanent failure");
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return CleanupOutcome.success(Set.of());
            }
        };
        SidecarRunResult realRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, failingPort);
        assertEquals(2, realRun.exitCode());
        Path resultFile = stateDir.resolve("results/batch-partial-real.json");
        String before = Files.readString(resultFile);

        SidecarRunResult dryRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, new DryRunUploadAdapter());

        assertEquals(0, dryRun.exitCode());
        assertTrue(dryRun.result().dryRun());
        assertEquals(before, Files.readString(resultFile));
    }
}
