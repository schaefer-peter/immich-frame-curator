package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.sidecar.adapters.state.FileBatchResultStore;
import dev.schaefer.immich.sidecar.adapters.state.JsonSidecarStateStore;
import dev.schaefer.immich.sidecar.application.SidecarRunResult;
import dev.schaefer.immich.sidecar.application.SidecarRunSettings;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SidecarRecoveryTest {

    @TempDir
    Path tempDir;

    @Test
    void discardedResultShortCircuitsBeforeStagedFileValidation() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-discarded", List.of("asset-a"));
        Files.delete(stagingDir.resolve("batches/batch-discarded/asset-a.jpg"));
        new FileBatchResultStore(stateDir).save(new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                "batch-discarded",
                BatchStatus.DISCARDED,
                SidecarTestSupport.NOW,
                SidecarTestSupport.NOW,
                List.of()));
        byte[] before = Files.readAllBytes(stateDir.resolve("results/batch-discarded.json"));
        AtomicInteger calls = new AtomicInteger();
        UploadPort port = countingPort(calls, UploadOutcome.uploaded("must-not-run"));

        SidecarRunResult run = SidecarTestSupport.service(
                        stateDir, new SidecarRunSettings(0, 1, List.of(), 1.0), new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertTrue(run.skipped());
        assertEquals(BatchStatus.DISCARDED, run.result().status());
        assertEquals(0, calls.get());
        assertEquals(
                new String(before, java.nio.charset.StandardCharsets.UTF_8),
                Files.readString(stateDir.resolve("results/batch-discarded.json")));
        assertFalse(Files.exists(stateDir.resolve("sidecar/state.json")));
    }

    @Test
    void cleanSuccessResultShortCircuitsBeforeStagedFileValidation() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-clean", List.of("asset-a"));
        Files.writeString(stagingDir.resolve("batches/batch-clean/asset-a.jpg"), "corrupted");
        new FileBatchResultStore(stateDir).save(new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                "batch-clean",
                BatchStatus.SUCCESS,
                SidecarTestSupport.NOW,
                SidecarTestSupport.NOW,
                List.of()));
        AtomicInteger calls = new AtomicInteger();
        UploadPort port = countingPort(calls, UploadOutcome.uploaded("must-not-run"));

        SidecarRunResult run = SidecarTestSupport.service(
                        stateDir, new SidecarRunSettings(0, 1, List.of(), 1.0), new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertTrue(run.skipped());
        assertEquals(BatchStatus.SUCCESS, run.result().status());
        assertEquals(0, calls.get());
    }

    @Test
    void corruptStateFailsBeforeAnyUpload() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-corrupt-state", List.of("asset-a", "asset-b"));
        Path stateFile = stateDir.resolve("sidecar/state.json");
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, "{not valid json");
        AtomicInteger calls = new AtomicInteger();
        UploadPort port = countingPort(calls, UploadOutcome.uploaded("sink-never"));

        IllegalStateException failure = assertThrows(
                IllegalStateException.class,
                () -> SidecarTestSupport.service(
                                stateDir, new SidecarRunSettings(0, 1, List.of(), 1.0), new ArrayList<>())
                        .run(stagingDir, port));

        assertTrue(failure.getMessage().contains("Failed to read sidecar state"), failure.getMessage());
        assertEquals(0, calls.get());
        assertFalse(Files.exists(stateDir.resolve("results/batch-corrupt-state.json")));
    }

    @Test
    void persistsTrackedSinkAssetIncrementallyAfterEachUploadedItem() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(
                stagingDir, "batch-incremental", List.of("asset-a", "asset-b"));
        List<String> calls = new ArrayList<>();
        List<Boolean> sawTrackedA = new ArrayList<>();
        UploadPort port = new UploadPort() {
            @Override
            public String adapterName() {
                return "fake";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                String assetId = request.item().assetId();
                calls.add(assetId);
                if ("asset-b".equals(assetId)) {
                    SidecarState state = new JsonSidecarStateStore(stateDir).load();
                    sawTrackedA.add(state.trackedAssets().stream()
                            .anyMatch(tracked -> "sink-a".equals(tracked.sinkAssetId())));
                    return UploadOutcome.failed("crash after first item");
                }
                return UploadOutcome.uploaded("sink-a");
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return CleanupOutcome.success(Set.of());
            }
        };

        SidecarRunResult run = SidecarTestSupport.service(
                        stateDir, new SidecarRunSettings(0, 1, List.of(), 1.0), new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(2, run.exitCode());
        assertEquals(List.of("asset-a", "asset-b"), calls);
        assertEquals(List.of(true), sawTrackedA);
        SidecarState finalState = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                List.of("sink-a"),
                finalState.trackedAssets().stream()
                        .map(tracked -> tracked.sinkAssetId())
                        .toList());
        assertEquals(BatchStatus.PARTIAL, finalState.lastBatchStatus());
        assertEquals(ItemStatus.FAILED, run.result().items().get(1).status());
    }

    private static UploadPort countingPort(AtomicInteger calls, UploadOutcome outcome) {
        return new UploadPort() {
            @Override
            public String adapterName() {
                return "fake";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                calls.incrementAndGet();
                return outcome;
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                calls.incrementAndGet();
                return CleanupOutcome.success(Set.of());
            }
        };
    }
}
