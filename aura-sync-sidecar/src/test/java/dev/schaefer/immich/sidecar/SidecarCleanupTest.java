package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.CleanupStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.sidecar.adapters.state.FileBatchResultStore;
import dev.schaefer.immich.sidecar.adapters.state.JsonSidecarStateStore;
import dev.schaefer.immich.sidecar.application.SidecarRunResult;
import dev.schaefer.immich.sidecar.application.SidecarRunSettings;
import dev.schaefer.immich.sidecar.application.SidecarService;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import dev.schaefer.immich.sidecar.domain.LocalIdentifiers;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.domain.TrackedAsset;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SidecarCleanupTest {

    private static final Instant OLD_UPLOAD = Instant.parse("2026-12-20T10:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void cleanupRemovesOnlyTrackedOldAssetsNotInAcceptedCurrentBatch() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-new", List.of("asset-a", "asset-b"));
        SidecarTestSupport.seedTracked(stateDir, List.of(
                tracked("batch-old", "asset-old-1", "sink-old-1"),
                tracked("batch-old", "asset-old-2", "sink-old-2"),
                tracked("batch-old-dup", "asset-a", "sink-a")));
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> UploadOutcome.uploaded("sink-" + assetId.substring("asset-".length())),
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunSettings settings = new SidecarRunSettings(
                0, 1, List.of(), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(BatchStatus.SUCCESS, run.result().status());
        assertEquals(CleanupStatus.SUCCEEDED, run.result().cleanupStatus());
        assertEquals(1, cleanupRequests.size());
        assertEquals("aura", cleanupRequests.get(0).sinkId());
        assertEquals(Set.of("sink-old-1", "sink-old-2"), sinkIds(cleanupRequests.get(0)));
        assertEquals(
                List.of(
                        new CleanupAsset("sink-old-1", "local-asset-old-1"),
                        new CleanupAsset("sink-old-2", "local-asset-old-2")),
                cleanupRequests.get(0).assets());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                List.of("sink-a", "sink-b"),
                state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList());
        assertEquals("batch-new", state.lastBatchId());
        assertEquals(BatchStatus.SUCCESS, state.lastBatchStatus());
    }

    @Test
    void defaultThresholdOneRequiresFullUploadAndBlocksCleanupOnPartial() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-partial", List.of("asset-a", "asset-b"));
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> "asset-a".equals(assetId)
                        ? UploadOutcome.uploaded("sink-a")
                        : UploadOutcome.failed("permanent failure"),
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunSettings defaults = SidecarRunSettings.defaults();

        SidecarRunResult run = SidecarTestSupport.service(stateDir, defaults, new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(2, run.exitCode());
        assertEquals(BatchStatus.PARTIAL, run.result().status());
        assertTrue(cleanupRequests.isEmpty());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                Set.of("sink-old", "sink-a"),
                Set.copyOf(state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList()));
        assertEquals(BatchStatus.PARTIAL, state.lastBatchStatus());
    }

    @Test
    void ratioZeroRequiresFullAcceptanceButDisablesCleanup() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-ratio-zero", List.of("asset-a", "asset-b"));
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 0.0);

        List<CleanupRequest> partialCleanupRequests = new ArrayList<>();
        UploadPort partialPort = port(
                assetId -> "asset-a".equals(assetId)
                        ? UploadOutcome.uploaded("sink-a")
                        : UploadOutcome.failed("permanent failure"),
                request -> {
                    partialCleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunResult partialRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, partialPort);
        assertEquals(2, partialRun.exitCode());
        assertEquals(BatchStatus.PARTIAL, partialRun.result().status());
        assertTrue(partialCleanupRequests.isEmpty());

        List<CleanupRequest> fullCleanupRequests = new ArrayList<>();
        UploadPort fullPort = port(
                assetId -> UploadOutcome.uploaded("sink-" + assetId.substring("asset-".length())),
                request -> {
                    fullCleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunResult fullRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, fullPort);

        assertEquals(0, fullRun.exitCode());
        assertEquals(BatchStatus.SUCCESS, fullRun.result().status());
        assertEquals(ItemStatus.UPLOADED, fullRun.result().items().get(0).status());
        assertEquals(ItemStatus.UPLOADED, fullRun.result().items().get(1).status());
        assertTrue(fullCleanupRequests.isEmpty());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                Set.of("sink-old", "sink-a", "sink-b"),
                Set.copyOf(state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList()));
    }

    @Test
    void exactSuccessRatioThresholdAcceptsBatchAndRunsCleanup() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-exact", List.of("asset-a", "asset-b"));
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> "asset-a".equals(assetId)
                        ? UploadOutcome.uploaded("sink-a")
                        : UploadOutcome.failed("permanent failure"),
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 0.5);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(BatchStatus.SUCCESS, run.result().status());
        assertEquals(ItemStatus.UPLOADED, run.result().items().get(0).status());
        assertEquals(ItemStatus.FAILED, run.result().items().get(1).status());
        assertEquals(1, cleanupRequests.size());
        assertEquals(Set.of("sink-old"), sinkIds(cleanupRequests.get(0)));
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(List.of("sink-a"), state.trackedAssets().stream()
                .map(TrackedAsset::sinkAssetId)
                .toList());
        assertEquals(BatchStatus.SUCCESS, state.lastBatchStatus());
    }

    @Test
    void belowThresholdRatioIsPartialAndSkipsCleanup() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(
                stagingDir, "batch-below", List.of("asset-a", "asset-b", "asset-c"));
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> "asset-a".equals(assetId)
                        ? UploadOutcome.uploaded("sink-a")
                        : UploadOutcome.failed("permanent failure"),
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 0.75);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(2, run.exitCode());
        assertEquals(BatchStatus.PARTIAL, run.result().status());
        assertTrue(cleanupRequests.isEmpty());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                Set.of("sink-old", "sink-a"),
                Set.copyOf(state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList()));
    }

    @Test
    void cleanupPolicyNoneDisablesReplacementCleanup() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(
                stagingDir,
                "batch-none",
                List.of("asset-a"),
                CleanupPolicy.NONE);
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> UploadOutcome.uploaded("sink-a"),
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(BatchStatus.SUCCESS, run.result().status());
        assertEquals(CleanupStatus.SKIPPED, run.result().cleanupStatus());
        assertTrue(cleanupRequests.isEmpty());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                Set.of("sink-old", "sink-a"),
                Set.copyOf(state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList()));
    }

    @Test
    void cleanupFailureRetainsUnremovedTrackingAndRetriesOnNextRunWithoutReuploading()
            throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-cleanup-retry", List.of("asset-a"));
        SidecarTestSupport.seedTracked(stateDir, List.of(
                tracked("batch-old", "asset-old-1", "sink-old-1"),
                tracked("batch-old", "asset-old-2", "sink-old-2")));
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 1.0);

        List<String> uploadCalls = new ArrayList<>();
        List<CleanupRequest> firstCleanupRequests = new ArrayList<>();
        UploadPort firstPort = port(
                assetId -> {
                    uploadCalls.add(assetId);
                    return UploadOutcome.uploaded("sink-a");
                },
                request -> {
                    firstCleanupRequests.add(request);
                    return CleanupOutcome.failure(
                            "cleanup failed for sink-old-2",
                            Set.of("sink-old-1"),
                            Set.of("sink-old-2"));
                });
        SidecarRunResult firstRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, firstPort);

        assertEquals(0, firstRun.exitCode());
        assertEquals(BatchStatus.SUCCESS, firstRun.result().status());
        assertEquals(CleanupStatus.FAILED, firstRun.result().cleanupStatus());
        assertNotNull(firstRun.result().cleanupError());
        assertTrue(firstRun.result().cleanupError().contains("sink-old-2"), firstRun.result().cleanupError());
        assertEquals(List.of("asset-a"), uploadCalls);
        assertEquals(
                List.of(new CleanupRequest(
                        "aura",
                        List.of(
                                new CleanupAsset("sink-old-1", "local-asset-old-1"),
                                new CleanupAsset("sink-old-2", "local-asset-old-2")))),
                firstCleanupRequests);
        assertEquals(ItemStatus.UPLOADED, firstRun.result().items().get(0).status());
        assertEquals("sink-a", firstRun.result().items().get(0).sinkAssetId());
        SidecarState firstState = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                Set.of("sink-old-2", "sink-a"),
                Set.copyOf(firstState.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList()));

        List<String> retryUploadCalls = new ArrayList<>();
        List<CleanupRequest> retryCleanupRequests = new ArrayList<>();
        UploadPort retryPort = port(
                assetId -> {
                    retryUploadCalls.add(assetId);
                    return UploadOutcome.failed("must not reupload");
                },
                request -> {
                    retryCleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunResult retryRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, retryPort);

        assertEquals(0, retryRun.exitCode());
        assertEquals(BatchStatus.SUCCESS, retryRun.result().status());
        assertEquals(CleanupStatus.SUCCEEDED, retryRun.result().cleanupStatus());
        assertTrue(retryRun.result().cleanupError() == null);
        assertTrue(retryUploadCalls.isEmpty());
        assertEquals(
                List.of(new CleanupRequest(
                        "aura",
                        List.of(new CleanupAsset("sink-old-2", "local-asset-old-2")))),
                retryCleanupRequests);
        assertEquals(ItemStatus.UPLOADED, retryRun.result().items().get(0).status());
        assertEquals("sink-a", retryRun.result().items().get(0).sinkAssetId());
        SidecarState finalState = new JsonSidecarStateStore(stateDir).load();
        assertEquals(List.of("sink-a"), finalState.trackedAssets().stream()
                .map(TrackedAsset::sinkAssetId)
                .toList());
        BatchResult stored = new FileBatchResultStore(stateDir)
                .find("batch-cleanup-retry")
                .orElseThrow();
        assertEquals(BatchStatus.SUCCESS, stored.status());
        assertEquals(CleanupStatus.SUCCEEDED, stored.cleanupStatus());
        assertTrue(stored.cleanupError() == null);
    }

    @Test
    void cleanupExceptionRetainsAllTrackingAndKeepsAcceptedBatchSuccess() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-cleanup-throws", List.of("asset-a"));
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        UploadPort port = new UploadPort() {
            @Override
            public String adapterName() {
                return "fake";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                return UploadOutcome.uploaded("sink-a");
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                throw new IllegalStateException("cleanup transport error");
            }
        };
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(BatchStatus.SUCCESS, run.result().status());
        assertEquals(CleanupStatus.FAILED, run.result().cleanupStatus());
        assertNotNull(run.result().cleanupError());
        assertTrue(run.result().cleanupError().contains("cleanup transport error"), run.result().cleanupError());
        assertEquals(ItemStatus.UPLOADED, run.result().items().get(0).status());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                Set.of("sink-old", "sink-a"),
                Set.copyOf(state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList()));
    }

    @Test
    void cleanupRetriesRetryableFailureWithBackoffAndRetriesOnlyRemainingTargets() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-cleanup-retryable", List.of("asset-a"));
        SidecarTestSupport.seedTracked(stateDir, List.of(
                tracked("batch-old", "asset-old-1", "sink-old-1"),
                tracked("batch-old", "asset-old-2", "sink-old-2")));
        List<Long> sleeps = new ArrayList<>();
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> UploadOutcome.uploaded("sink-a"),
                request -> {
                    cleanupRequests.add(request);
                    if (cleanupRequests.size() == 1) {
                        return CleanupOutcome.failure(
                                "HTTP 429",
                                Set.of("sink-old-1"),
                                Set.of("sink-old-2"),
                                true);
                    }
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunSettings settings = new SidecarRunSettings(0, 3, List.of(2500L, 5000L), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, sleeps)
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(CleanupStatus.SUCCEEDED, run.result().cleanupStatus());
        assertEquals(List.of(2500L), sleeps);
        assertEquals(2, cleanupRequests.size());
        assertEquals(
                List.of(new CleanupAsset("sink-old-2", "local-asset-old-2")),
                cleanupRequests.get(1).assets());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                List.of("sink-a"),
                state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList());
    }

    @Test
    void cleanupPermanentFailureIsNotRetried() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-cleanup-permanent", List.of("asset-a"));
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        List<Long> sleeps = new ArrayList<>();
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> UploadOutcome.uploaded("sink-a"),
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.failure(
                            "remove_asset permanently rejected",
                            Set.of(),
                            Set.of("sink-old"),
                            false);
                });
        SidecarRunSettings settings = new SidecarRunSettings(0, 3, List.of(2500L, 5000L), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, sleeps)
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(CleanupStatus.FAILED, run.result().cleanupStatus());
        assertEquals(1, cleanupRequests.size());
        assertTrue(sleeps.isEmpty(), sleeps.toString());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                Set.of("sink-old", "sink-a"),
                Set.copyOf(state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList()));
    }

    @Test
    void cleanupExcludesTargetsWhoseLocalIdentifierBelongsToCurrentBatch() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-local-guard", List.of("asset-a"));
        String currentLocalIdentifier = LocalIdentifiers.forAsset("aura", "asset-a");
        SidecarTestSupport.seedTracked(stateDir, List.of(
                new TrackedAsset(
                        "batch-old",
                        "asset-old-same-local",
                        currentLocalIdentifier,
                        "sink-old-same-local",
                        OLD_UPLOAD),
                tracked("batch-old", "asset-old-other", "sink-old-other")));
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> UploadOutcome.uploaded("sink-a"),
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(1, cleanupRequests.size());
        assertEquals(Set.of("sink-old-other"), sinkIds(cleanupRequests.get(0)));
    }

    @Test
    void cleanupRetryAfterSuccessDoesNotReuploadFailedOrSkippedItems() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(
                stagingDir, "batch-cleanup-only", List.of("asset-a", "asset-b"));
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        SidecarRunSettings settings = new SidecarRunSettings(0, 1, List.of(), 0.5);
        List<String> firstUploads = new ArrayList<>();
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort firstPort = port(
                assetId -> {
                    firstUploads.add(assetId);
                    if ("asset-a".equals(assetId)) {
                        return UploadOutcome.uploaded("sink-a");
                    }
                    return UploadOutcome.failed("permanent upload failure");
                },
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.failure(
                            "cleanup failed", Set.of(), Set.of("sink-old"), false);
                });

        SidecarRunResult firstRun = SidecarTestSupport.service(
                        stateDir, new SidecarRunSettings(0, 3, List.of(0L, 0L), 0.5), new ArrayList<>())
                .run(stagingDir, firstPort);

        assertEquals(0, firstRun.exitCode());
        assertEquals(BatchStatus.SUCCESS, firstRun.result().status());
        assertEquals(CleanupStatus.FAILED, firstRun.result().cleanupStatus());
        assertEquals(List.of("asset-a", "asset-b"), firstUploads);
        assertEquals(ItemStatus.FAILED, firstRun.result().items().get(1).status());
        assertEquals(1, cleanupRequests.size());

        List<String> secondUploads = new ArrayList<>();
        List<CleanupRequest> secondCleanup = new ArrayList<>();
        UploadPort secondPort = port(
                assetId -> {
                    secondUploads.add(assetId);
                    return UploadOutcome.failed("must not reupload");
                },
                request -> {
                    secondCleanup.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });

        SidecarRunResult secondRun = SidecarTestSupport.service(stateDir, settings, new ArrayList<>())
                .run(stagingDir, secondPort);

        assertEquals(0, secondRun.exitCode());
        assertEquals(BatchStatus.SUCCESS, secondRun.result().status());
        assertEquals(CleanupStatus.SUCCEEDED, secondRun.result().cleanupStatus());
        assertTrue(secondUploads.isEmpty(), secondUploads.toString());
        assertEquals(1, secondCleanup.size());
        assertEquals(Set.of("sink-old"), sinkIds(secondCleanup.get(0)));
        assertEquals(2, secondRun.result().items().size());
        assertEquals(ItemStatus.UPLOADED, secondRun.result().items().get(0).status());
        assertEquals("sink-a", secondRun.result().items().get(0).sinkAssetId());
        assertEquals(ItemStatus.FAILED, secondRun.result().items().get(1).status());
        assertEquals("permanent upload failure", secondRun.result().items().get(1).error());
        SidecarState state = new JsonSidecarStateStore(stateDir).load();
        assertEquals(
                List.of("sink-a"),
                state.trackedAssets().stream().map(TrackedAsset::sinkAssetId).toList());
    }

    @Test
    void emptyManifestGuardNeverTriggersCleanupOrStateChanges() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-nonempty", List.of("asset-a"));
        SidecarTestSupport.seedTracked(stateDir, List.of(tracked("batch-old", "asset-old", "sink-old")));
        String stateBefore = java.nio.file.Files.readString(stateDir.resolve("sidecar/state.json"));
        ManifestReader emptyReader = new ManifestReader() {
            @Override
            public Manifest readAndValidate(Path ignored) {
                return new Manifest(
                        Manifest.CURRENT_SCHEMA_VERSION,
                        "batch-empty",
                        SidecarTestSupport.GENERATED_AT,
                        Manifest.SINK_ID,
                        false,
                        new ManifestWindow(LocalDate.of(2026, 12, 22), 14, 14),
                        CleanupPolicy.REPLACE_TRACKED,
                        List.of());
            }
        };
        List<CleanupRequest> cleanupRequests = new ArrayList<>();
        UploadPort port = port(
                assetId -> UploadOutcome.uploaded("sink-" + assetId),
                request -> {
                    cleanupRequests.add(request);
                    return CleanupOutcome.success(sinkIds(request));
                });
        SidecarService service = new SidecarService(
                emptyReader,
                new JsonSidecarStateStore(stateDir),
                new FileBatchResultStore(stateDir),
                Clock.fixed(SidecarTestSupport.NOW, ZoneOffset.UTC),
                new SidecarRunSettings(0, 1, List.of(), 1.0),
                millis -> { });
        IllegalArgumentException failure =
                assertThrows(IllegalArgumentException.class, () -> service.run(stagingDir, port));
        assertTrue(failure.getMessage().contains("items"), failure.getMessage());
        assertTrue(cleanupRequests.isEmpty());
        assertEquals(stateBefore, java.nio.file.Files.readString(stateDir.resolve("sidecar/state.json")));
        assertFalse(java.nio.file.Files.exists(stateDir.resolve("results/batch-empty.json")));
    }

    private static TrackedAsset tracked(String batchId, String assetId, String sinkAssetId) {
        return new TrackedAsset(
                batchId,
                assetId,
                "local-" + assetId,
                sinkAssetId,
                OLD_UPLOAD);
    }

    private static UploadPort port(
            Function<String, UploadOutcome> uploadHandler,
            Function<CleanupRequest, CleanupOutcome> cleanupHandler) {
        return new UploadPort() {
            @Override
            public String adapterName() {
                return "fake";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                return uploadHandler.apply(request.item().assetId());
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return cleanupHandler.apply(request);
            }
        };
    }

    private static Set<String> sinkIds(CleanupRequest request) {
        return request.assets().stream()
                .map(CleanupAsset::sinkAssetId)
                .collect(java.util.stream.Collectors.toCollection(java.util.LinkedHashSet::new));
    }
}
