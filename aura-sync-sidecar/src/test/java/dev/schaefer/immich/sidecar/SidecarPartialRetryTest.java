package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchResultItem;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.sidecar.adapters.state.FileBatchResultStore;
import dev.schaefer.immich.sidecar.adapters.state.JsonSidecarStateStore;
import dev.schaefer.immich.sidecar.application.SidecarRunResult;
import dev.schaefer.immich.sidecar.application.SidecarRunSettings;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SidecarPartialRetryTest {

    @TempDir
    Path tempDir;

    @Test
    void partialBatchRetrySkipsUploadedItemsAndRetriesFailedAndUnattemptedIdempotently()
            throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(
                stagingDir, "batch-partial", List.of("asset-a", "asset-b", "asset-c"));
        SidecarRunSettings settings = new SidecarRunSettings(
                500, 3, List.of(2000L, 4000L, 8000L), 1.0);

        List<String> firstCalls = new ArrayList<>();
        UploadPort firstPort = port(assetId -> {
            firstCalls.add(assetId);
            if ("asset-a".equals(assetId)) {
                return UploadOutcome.uploaded("sink-a");
            }
            return UploadOutcome.failed("permanent failure on b");
        });
        SidecarRunResult firstRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, firstPort);

        assertEquals(2, firstRun.exitCode());
        assertEquals(BatchStatus.PARTIAL, firstRun.result().status());
        assertEquals(List.of("asset-a", "asset-b"), firstCalls);
        BatchResultItem firstUploaded = firstRun.result().items().get(0);
        assertEquals(ItemStatus.UPLOADED, firstUploaded.status());
        assertEquals("sink-a", firstUploaded.sinkAssetId());
        assertEquals(ItemStatus.FAILED, firstRun.result().items().get(1).status());
        assertEquals(ItemStatus.SKIPPED, firstRun.result().items().get(2).status());

        List<String> retryCalls = new ArrayList<>();
        List<Long> retrySleeps = new ArrayList<>();
        UploadPort retryPort = port(assetId -> {
            retryCalls.add(assetId);
            return UploadOutcome.uploaded("sink-" + assetId.substring("asset-".length()));
        });
        SidecarRunResult retryRun = SidecarTestSupport.service(stateDir, settings, retrySleeps)
                .run(stagingDir, retryPort);

        assertEquals(0, retryRun.exitCode());
        assertEquals(BatchStatus.SUCCESS, retryRun.result().status());
        assertEquals(List.of("asset-b", "asset-c"), retryCalls);
        assertEquals(List.of(500L), retrySleeps);
        BatchResult result = new FileBatchResultStore(stateDir).find("batch-partial").orElseThrow();
        assertEquals(3, result.items().size());
        assertEquals(ItemStatus.UPLOADED, result.items().get(0).status());
        assertEquals("sink-a", result.items().get(0).sinkAssetId());
        assertEquals(firstUploaded.localIdentifier(), result.items().get(0).localIdentifier());
        assertEquals(firstUploaded.attempts(), result.items().get(0).attempts());
        assertEquals(firstUploaded.startedAt(), result.items().get(0).startedAt());
        assertEquals(firstUploaded.finishedAt(), result.items().get(0).finishedAt());
        assertNull(result.items().get(0).error());
        assertEquals(ItemStatus.UPLOADED, result.items().get(1).status());
        assertEquals("sink-b", result.items().get(1).sinkAssetId());
        assertEquals(1, result.items().get(1).attempts());
        assertEquals(ItemStatus.UPLOADED, result.items().get(2).status());
        assertEquals("sink-c", result.items().get(2).sinkAssetId());

        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(BatchStatus.SUCCESS, state.lastBatchStatus());
        assertEquals(3, state.trackedAssets().size());
        assertEquals(
                Set.of("sink-a", "sink-b", "sink-c"),
                Set.copyOf(state.trackedAssets().stream().map(asset -> asset.sinkAssetId()).toList()));
        assertEquals(
                List.of("sink-a", "sink-b", "sink-c"),
                state.trackedAssets().stream().map(asset -> asset.sinkAssetId()).toList());
        assertEquals("batch-partial", state.lastBatchId());
    }

    @Test
    void repeatedPartialRetryPreservesEarlierUploadsAndUpdatesFailedItem() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(
                stagingDir, "batch-repeat", List.of("asset-a", "asset-b", "asset-c"));
        SidecarRunSettings settings = new SidecarRunSettings(
                0, 1, List.of(), 1.0);

        UploadPort firstPort = port(assetId -> {
            if ("asset-a".equals(assetId)) {
                return UploadOutcome.uploaded("sink-a");
            }
            return UploadOutcome.failed("first failure");
        });
        assertEquals(2, SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, firstPort).exitCode());

        List<String> retryCalls = new ArrayList<>();
        UploadPort retryPort = port(assetId -> {
            retryCalls.add(assetId);
            return UploadOutcome.failed("second failure");
        });
        SidecarRunResult retryRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, retryPort);

        assertEquals(2, retryRun.exitCode());
        assertEquals(BatchStatus.PARTIAL, retryRun.result().status());
        assertEquals(List.of("asset-b"), retryCalls);
        BatchResult result = retryRun.result();
        assertEquals(3, result.items().size());
        assertEquals(ItemStatus.UPLOADED, result.items().get(0).status());
        assertEquals("sink-a", result.items().get(0).sinkAssetId());
        assertEquals(ItemStatus.FAILED, result.items().get(1).status());
        assertEquals("second failure", result.items().get(1).error());
        assertEquals(ItemStatus.SKIPPED, result.items().get(2).status());
        assertEquals(
                "not attempted after earlier item failure",
                result.items().get(2).error());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(List.of("sink-a"), state.trackedAssets().stream()
                .map(asset -> asset.sinkAssetId())
                .toList());
    }

    @Test
    void failedItemWithKnownSinkAssetIdIsTrackedAndCleanedByLaterAcceptedBatch() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-failed", List.of("asset-a"));
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 1.0);

        UploadPort failedPort = port(assetId ->
                new UploadOutcome(ItemStatus.FAILED, "sink-a", "crop failed", 1, false));
        SidecarRunResult failedRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, failedPort);

        assertEquals(2, failedRun.exitCode());
        assertEquals(BatchStatus.PARTIAL, failedRun.result().status());
        assertEquals(ItemStatus.FAILED, failedRun.result().items().get(0).status());
        assertEquals("sink-a", failedRun.result().items().get(0).sinkAssetId());
        assertEquals("crop failed", failedRun.result().items().get(0).error());
        String localIdentifier = failedRun.result().items().get(0).localIdentifier();
        SidecarState failedState = new JsonSidecarStateStore(stateDir).load();
        assertEquals(1, failedState.trackedAssets().size());
        assertEquals("sink-a", failedState.trackedAssets().get(0).sinkAssetId());
        assertEquals(localIdentifier, failedState.trackedAssets().get(0).localIdentifier());

        SidecarTestSupport.writeManifest(stagingDir, "batch-next", List.of("asset-b"));
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort nextPort = new UploadPort() {
            @Override
            public String adapterName() {
                return "fake";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                return UploadOutcome.uploaded("sink-b");
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                cleanupRequests.add(request);
                return CleanupOutcome.success(Set.copyOf(request.assets().stream()
                        .map(CleanupAsset::sinkAssetId)
                        .toList()));
            }
        };
        SidecarRunResult nextRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, nextPort);

        assertEquals(0, nextRun.exitCode());
        assertEquals(BatchStatus.SUCCESS, nextRun.result().status());
        assertEquals(1, cleanupRequests.size());
        assertEquals(List.of(new CleanupAsset("sink-a", localIdentifier)), cleanupRequests.get(0).assets());
        SidecarState finalState = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                List.of("sink-b"),
                finalState.trackedAssets().stream().map(asset -> asset.sinkAssetId()).toList());
    }

    @Test
    void retryableFailureAfterBatchUpdatePreservesKnownSinkAssetIdForTracking() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-known-sink", List.of("asset-a"));
        SidecarRunSettings settings = new SidecarRunSettings(0, 2, List.of(0L, 0L), 1.0);
        List<String> calls = new ArrayList<>();
        UploadPort retryPort = port(assetId -> {
            calls.add(assetId);
            if (calls.size() == 1) {
                return new UploadOutcome(ItemStatus.FAILED, "sink-a", "crop 503", 1, true);
            }
            return UploadOutcome.retryableFailure("frames 503", 1);
        });

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, retryPort);

        assertEquals(2, run.exitCode());
        assertEquals(BatchStatus.PARTIAL, run.result().status());
        assertEquals(2, calls.size());
        assertEquals(ItemStatus.FAILED, run.result().items().get(0).status());
        assertEquals("sink-a", run.result().items().get(0).sinkAssetId());
        assertEquals("frames 503", run.result().items().get(0).error());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(1, state.trackedAssets().size());
        assertEquals("sink-a", state.trackedAssets().get(0).sinkAssetId());
    }

    private static UploadPort port(Function<String, UploadOutcome> handler) {
        return new UploadPort() {
            @Override
            public String adapterName() {
                return "fake";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                return handler.apply(request.item().assetId());
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return CleanupOutcome.success(Set.of());
            }
        };
    }

    @SuppressWarnings("unused")
    private static void assertItem(
            BatchResultItem item,
            ItemStatus status,
            String sinkAssetId,
            int attempts,
            String error) {
        assertEquals(status, item.status());
        assertEquals(sinkAssetId, item.sinkAssetId());
        assertEquals(attempts, item.attempts());
        assertEquals(error, item.error());
    }
}
