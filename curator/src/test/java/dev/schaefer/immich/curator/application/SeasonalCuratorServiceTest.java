package dev.schaefer.immich.curator.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.adapters.sink.LocalStagingSink;
import dev.schaefer.immich.curator.adapters.state.JsonFileStateStore;
import dev.schaefer.immich.curator.domain.CaptureDates;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.FrameAsset;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.domain.UploadedAsset;
import dev.schaefer.immich.curator.ports.CuratorStateStore;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.FrameUpload;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.manifest.ManifestWindow;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class SeasonalCuratorServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final TimeWindowScorer SCORER = (candidates, now) ->
            candidates.stream().map(asset -> new ScoredAsset(asset, 1.0)).toList();

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void dryRunLeavesStateAndStagingUntouchedWhileLiveRunStagesWithoutConfirmingUploads()
            throws IOException {
        Path stateFile = tempDir.resolve("data/state.json");
        Path stagingDirectory = tempDir.resolve("staging");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        ImmichAssetSource source = sourceWithDownloads(Set.of("asset-a"), "asset-a");
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        SeasonalCuratorService service = serviceWithSource(stateStore, sink, CLOCK, source);

        CuratorRunResult dryRun = service.run(true);

        assertFalse(dryRun.syncResult().applied());
        assertFalse(Files.exists(stateFile));
        assertFalse(Files.exists(stagingDirectory));

        CuratorRunResult liveRun = service.run(false);

        assertTrue(liveRun.syncResult().applied());
        assertTrue(Files.isRegularFile(stateFile));
        Manifest manifest = new ManifestReader().readAndValidate(stagingDirectory);
        assertEquals(Manifest.CURRENT_SCHEMA_VERSION, manifest.schemaVersion());
        assertEquals(Manifest.SINK_ID, manifest.sinkId());
        assertFalse(manifest.dryRun());
        assertEquals(CleanupPolicy.REPLACE_TRACKED, manifest.cleanupPolicy());
        assertEquals(new ManifestWindow(LocalDate.of(2026, 12, 22), 14, 14), manifest.window());
        assertTrue(manifest.batchId().startsWith(LocalStagingSink.ID + "-"));
        assertEquals(1, manifest.items().size());
        ManifestItem item = manifest.items().get(0);
        assertEquals("asset-a", item.assetId());
        assertEquals("asset-a.jpg", item.fileName());
        assertEquals("batches/" + manifest.batchId() + "/asset-a.jpg", item.stagedFile());
        assertEquals(Instant.parse("2025-12-22T10:00:00Z"), item.capturedAt());
        assertEquals(LocalDate.of(2025, 12, 22), item.captureDate());
        assertEquals(4000, item.width());
        assertEquals(3000, item.height());
        assertTrue(Files.isRegularFile(stagingDirectory.resolve(item.stagedFile())));

        CuratorState state = stateStore.load();
        assertFalse(state.lastShownAt().containsKey("asset-a"));
        assertTrue(state.uploadedAssets().isEmpty());
        assertEquals(1, state.pendingUploads().size());
        assertEquals("asset-a", state.pendingUploads().get(0).immichAssetId());
        assertEquals(LocalStagingSink.ID, state.pendingUploads().get(0).sinkId());
        assertEquals(manifest.batchId(), state.pendingUploads().get(0).batchId());
        assertEquals(LocalDate.of(2026, 12, 22), state.lastSuccessfulRunDate());
    }

    @Test
    void liveRunStagesOnlyDownloadableAssetsAndSkipsFailedDownloads() throws IOException {
        Path stateFile = tempDir.resolve("data/state.json");
        Path stagingDirectory = tempDir.resolve("staging");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        ImmichAssetSource source = sourceWithDownloads(Set.of("asset-b"), "asset-a", "asset-b");
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        SeasonalCuratorService service = serviceWithSource(stateStore, sink, CLOCK, source);

        CuratorRunResult result = service.run(false);

        assertTrue(result.syncResult().applied());
        assertEquals(List.of("asset-b"), result.syncResult().assetIds());
        Manifest manifest = new ManifestReader().readAndValidate(stagingDirectory);
        assertEquals(
                List.of("asset-b"),
                manifest.items().stream().map(ManifestItem::assetId).toList());
        CuratorState state = stateStore.load();
        assertTrue(state.uploadedAssets().isEmpty());
        assertEquals(1, state.pendingUploads().size());
        assertEquals("asset-b", state.pendingUploads().get(0).immichAssetId());
    }

    @Test
    void liveRunSkipsSelectedAssetWithUnknownDimensionsAndRemovesItsPendingUpload() throws IOException {
        Path stateFile = tempDir.resolve("data/state.json");
        Path stagingDirectory = tempDir.resolve("staging");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        ImmichAsset zeroWidth = new ImmichAsset(
                "asset-zero",
                "IMAGE",
                "asset-zero.jpg",
                Instant.parse("2025-12-22T10:00:00Z"),
                false,
                false,
                false,
                0,
                3000);
        ImmichAsset good = new ImmichAsset(
                "asset-good",
                "IMAGE",
                "asset-good.jpg",
                Instant.parse("2025-12-22T11:00:00Z"),
                false,
                false,
                false,
                4000,
                3000);
        ImmichAssetSource source = new ImmichAssetSource() {
            @Override
            public List<ImmichAsset> fetchAssets() {
                return List.of(zeroWidth, good);
            }

            @Override
            public Optional<byte[]> downloadOriginal(String assetId) {
                return Optional.of(("image-" + assetId).getBytes(StandardCharsets.UTF_8));
            }
        };
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        SeasonalCuratorService service = serviceWithSource(stateStore, sink, CLOCK, source);

        CuratorRunResult result = service.run(false);

        assertTrue(result.syncResult().applied());
        assertEquals(List.of("asset-good"), result.syncResult().assetIds());
        Manifest manifest = new ManifestReader().readAndValidate(stagingDirectory);
        assertEquals(
                List.of("asset-good"),
                manifest.items().stream().map(ManifestItem::assetId).toList());
        CuratorState state = stateStore.load();
        assertEquals(
                List.of("asset-good"),
                state.pendingUploads().stream().map(upload -> upload.immichAssetId()).toList());
    }

    @Test
    void selectionExcludesUnknownDimensionsWithoutConsumingBatchSlots() {
        Path stateFile = tempDir.resolve("data/state.json");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        Instant firstCapture = Instant.parse("2025-12-22T10:00:00Z");
        ImmichAsset missingDimensions = new ImmichAsset(
                "asset-a-missing", "IMAGE", "missing.jpg", firstCapture,
                false, false, false, null, null);
        ImmichAsset zeroDimensions = new ImmichAsset(
                "asset-b-zero", "IMAGE", "zero.jpg", firstCapture.plusSeconds(3600),
                false, false, false, 0, 3000);
        ImmichAsset valid = new ImmichAsset(
                "asset-c-valid", "IMAGE", "valid.jpg", firstCapture.plusSeconds(7200),
                false, false, false, 4000, 3000);
        ImmichAssetSource source = () -> List.of(missingDimensions, zeroDimensions, valid);
        RecordingSink sink = new RecordingSink("recording");
        TimeWindowScorer seasonalFilter = new SeasonalWindowFilter(14, false, true, null, null);
        SeasonalCuratorService service = serviceWithScorer(
                stateStore, sink, CLOCK, 1, seasonalFilter, source);

        CuratorRunResult result = service.run(false);

        assertEquals(
                List.of("asset-c-valid"),
                result.selectedAssets().stream().map(scored -> scored.asset().id()).toList());
        assertTrue(result.syncResult().applied());
        assertEquals(List.of("asset-c-valid"), result.syncResult().assetIds());
    }

    @Test
    void allUnknownDimensionsCompleteAsNoSelectionInsteadOfFailingStaging() {
        Path stateFile = tempDir.resolve("data/state.json");
        Path stagingDirectory = tempDir.resolve("staging");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        Instant seasonalCapture = Instant.parse("2025-12-22T10:00:00Z");
        ImmichAsset missing = new ImmichAsset(
                "asset-missing", "IMAGE", "missing.jpg", seasonalCapture,
                false, false, false, null, null);
        ImmichAsset zero = new ImmichAsset(
                "asset-zero", "IMAGE", "zero.jpg", seasonalCapture,
                false, false, false, 0, 0);
        ImmichAssetSource source = () -> List.of(missing, zero);
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        SeasonalCuratorService service = serviceWithScorer(
                stateStore,
                sink,
                CLOCK,
                10,
                new SeasonalWindowFilter(14, false, true, null, null),
                source);

        CuratorRunResult result = service.run(false);

        assertTrue(result.selectedAssets().isEmpty());
        assertFalse(result.syncResult().applied());
        assertTrue(stateStore.load().pendingUploads().isEmpty());
        assertEquals(LocalDate.of(2026, 12, 22), stateStore.load().lastSuccessfulRunDate());
        assertFalse(Files.exists(stagingDirectory));
    }

    @Test
    void runFailsWithoutReplacingManifestWhenNoSelectedAssetCanBeDownloaded() throws IOException {
        Path stateFile = tempDir.resolve("data/state.json");
        Path stagingDirectory = tempDir.resolve("staging");
        Files.createDirectories(stagingDirectory);
        Path manifestFile = stagingDirectory.resolve("manifest.json");
        Files.writeString(manifestFile, "existing-manifest");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        ImmichAssetSource source = sourceWithDownloads(Set.of(), "asset-a");
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper, source);
        SeasonalCuratorService service = serviceWithSource(stateStore, sink, CLOCK, source);

        assertThrows(IllegalStateException.class, () -> service.run(false));

        assertEquals("existing-manifest", Files.readString(manifestFile));
        assertTrue(stateStore.load().uploadedAssets().isEmpty());
    }

    @Test
    void secondLiveRunIsRejectedWhileFirstHoldsLock() throws Exception {
        Path stateFile = tempDir.resolve("data/state.json");
        Path stagingDirectory = tempDir.resolve("staging");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        ImmichAssetSource source = sourceWithDownloads(Set.of("asset-a"), "asset-a");
        BlockingSink sink = new BlockingSink(
                new LocalStagingSink(stagingDirectory, objectMapper, source));
        SeasonalCuratorService service = serviceWithSource(stateStore, sink, CLOCK, source);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<CuratorRunResult> firstRun = executor.submit(() -> service.run(false));
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS));

            assertThrows(IllegalStateException.class, () -> service.run(false));

            CuratorRunResult dryRun = service.run(true);
            assertFalse(dryRun.syncResult().applied());

            sink.release.countDown();
            assertTrue(firstRun.get(5, TimeUnit.SECONDS).syncResult().applied());
            CuratorState state = stateStore.load();
            assertEquals(1, state.pendingUploads().size());
            assertTrue(state.uploadedAssets().isEmpty());
            assertEquals(LocalDate.of(2026, 12, 22), state.lastSuccessfulRunDate());
        } finally {
            sink.release.countDown();
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void corruptStateAbortsBeforeSinkIsCalled() throws IOException {
        Path stateFile = tempDir.resolve("data/state.json");
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, "{}");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        SeasonalCuratorService service = service(stateStore, sink, CLOCK, "asset-a");

        assertThrows(IllegalStateException.class, () -> service.run(false));

        assertTrue(sink.allUploads.isEmpty());
        assertEquals("{}", Files.readString(stateFile));
    }

    @Test
    void cleanupTargetsOnlyRecordedSinkAssetIdsForThisSink() {
        JsonFileStateStore stateStore = new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        SeasonalCuratorService service = service(stateStore, sink, CLOCK, "asset-a", "asset-b");
        service.run(false);
        CuratorState state = stateStore.load();
        assertEquals(2, state.uploadedAssets().size());
        UploadedAsset assetARecord = state.uploadedAssets().stream()
                .filter(asset -> asset.immichAssetId().equals("asset-a"))
                .findFirst()
                .orElseThrow();
        UploadedAsset assetBRecord = state.uploadedAssets().stream()
                .filter(asset -> asset.immichAssetId().equals("asset-b"))
                .findFirst()
                .orElseThrow();
        sink.addManualItem("manual-asset", "manual-item");

        // Simulate state knowing only about asset-a while asset-b and a manual item exist in the sink.
        stateStore.save(new CuratorState(state.lastShownAt(), List.of(assetARecord), List.of()), false);

        FrameCleanupResult result = service.cleanup(false);

        assertEquals(List.of(assetARecord.sinkAssetId()), result.removedAssetIds());
        assertFalse(sink.stored.contains(assetARecord.sinkAssetId()));
        assertTrue(sink.stored.contains(assetBRecord.sinkAssetId()));
        assertTrue(sink.stored.contains("manual-item"));
        assertTrue(stateStore.load().uploadedAssets().isEmpty());
    }

    @Test
    void cleanupDryRunAndFailureLeaveStateAndSinkUnchanged() {
        JsonFileStateStore stateStore = new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        SeasonalCuratorService service = service(stateStore, sink, CLOCK, "asset-a");
        service.run(false);
        sink.addManualItem("manual-asset", "manual-item");
        CuratorState before = stateStore.load();
        List<String> storedBefore = List.copyOf(sink.stored);

        FrameCleanupResult dryRun = service.cleanup(true);

        assertTrue(dryRun.dryRun());
        assertFalse(dryRun.applied());
        assertEquals(List.of(before.uploadedAssets().get(0).sinkAssetId()), dryRun.removedAssetIds());
        assertEquals(before, stateStore.load());
        assertEquals(storedBefore, sink.stored);

        sink.throwOnCleanup = true;
        assertThrows(IllegalStateException.class, () -> service.cleanup(false));
        assertEquals(before, stateStore.load());
        assertEquals(storedBefore, sink.stored);
    }

    @Test
    void appliedResultWithoutSinkIdIsNotRecorded() {
        JsonFileStateStore stateStore = new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        sink.reportViaCallback = false;
        sink.reportInResult = false;
        SeasonalCuratorService service = service(stateStore, sink, CLOCK, "asset-a");

        assertThrows(IllegalStateException.class, () -> service.run(false));

        CuratorState state = stateStore.load();
        assertTrue(state.uploadedAssets().isEmpty());
        assertTrue(state.lastShownAt().isEmpty());
        assertEquals(1, state.pendingUploads().size());
    }

    @Test
    void reuploadKeepsPreviousSinkAssetId() {
        JsonFileStateStore stateStore = new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        service(stateStore, sink, CLOCK, "asset-a").run(false);
        String firstSinkAssetId = stateStore.load().uploadedAssets().get(0).sinkAssetId();

        Clock later = Clock.fixed(NOW.plus(Duration.ofDays(31)), ZoneOffset.UTC);
        service(stateStore, sink, later, "asset-a").run(false);

        List<UploadedAsset> uploaded = stateStore.load().uploadedAssets();
        assertEquals(2, uploaded.size());
        assertEquals(Set.of(firstSinkAssetId, sink.allUploads.get(1).sinkAssetId()),
                uploaded.stream().map(UploadedAsset::sinkAssetId).collect(java.util.stream.Collectors.toSet()));
        assertTrue(uploaded.stream().allMatch(asset -> asset.sinkId().equals("recording")));
    }

    @Test
    void failureAfterPartialUploadKeepsUploadedIdsAndReconcilesRemainingPending() {
        JsonFileStateStore stateStore = new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        sink.failAfterUploadingAssetId = "asset-a";
        SeasonalCuratorService service = service(stateStore, sink, CLOCK, "asset-a", "asset-b");

        assertThrows(IllegalStateException.class, () -> service.run(false));

        CuratorState afterFailure = stateStore.load();
        assertEquals(1, afterFailure.uploadedAssets().size());
        UploadedAsset uploadedA = afterFailure.uploadedAssets().get(0);
        assertEquals("asset-a", uploadedA.immichAssetId());
        assertEquals(NOW, afterFailure.lastShownAt().get("asset-a"));
        assertEquals(1, afterFailure.pendingUploads().size());
        assertEquals("asset-b", afterFailure.pendingUploads().get(0).immichAssetId());

        sink.failAfterUploadingAssetId = null;
        service.run(false);

        CuratorState afterRecovery = stateStore.load();
        assertEquals(Set.of("asset-a", "asset-b"),
                afterRecovery.uploadedAssets().stream().map(UploadedAsset::immichAssetId)
                        .collect(java.util.stream.Collectors.toSet()));
        assertTrue(afterRecovery.pendingUploads().isEmpty());
        assertEquals(2, sink.allUploads.size());
    }

    @Test
    void rerunAfterStateSaveFailureDoesNotDuplicateUpload() {
        JsonFileStateStore delegate = new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        FailingOnceStateStore stateStore = new FailingOnceStateStore(delegate, 2);
        RecordingSink sink = new RecordingSink("recording");
        SeasonalCuratorService service = service(stateStore, sink, CLOCK, "asset-a");

        assertThrows(UncheckedIOException.class, () -> service.run(false));
        assertEquals(1, sink.allUploads.size());
        CuratorState afterFailure = delegate.load();
        assertTrue(afterFailure.uploadedAssets().isEmpty());
        assertEquals(1, afterFailure.pendingUploads().size());

        service.run(false);

        assertEquals(1, sink.allUploads.size());
        CuratorState recovered = delegate.load();
        assertEquals(1, recovered.uploadedAssets().size());
        assertEquals(sink.allUploads.get(0).sinkAssetId(), recovered.uploadedAssets().get(0).sinkAssetId());
        assertTrue(recovered.pendingUploads().isEmpty());
        assertEquals(NOW, recovered.lastShownAt().get("asset-a"));
    }

    @Test
    void secondLiveRunOnSameDayIsSkipped() {
        JsonFileStateStore stateStore =
                new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        SeasonalCuratorService service = service(stateStore, sink, CLOCK, 0, ZoneOffset.UTC, "asset-a");

        CuratorRunResult first = service.run(false);

        assertFalse(first.alreadyRanToday());
        assertTrue(first.syncResult().applied());
        assertEquals(1, sink.allUploads.size());
        assertEquals(LocalDate.of(2026, 12, 22), stateStore.load().lastSuccessfulRunDate());

        CuratorRunResult second = service.run(false);

        assertTrue(second.alreadyRanToday());
        assertTrue(second.selectedAssets().isEmpty());
        assertFalse(second.syncResult().applied());
        assertEquals(1, sink.allUploads.size());
        assertEquals(LocalDate.of(2026, 12, 22), stateStore.load().lastSuccessfulRunDate());

        CuratorRunResult forced = service.run(false, true);

        assertFalse(forced.alreadyRanToday());
        assertTrue(forced.syncResult().applied());
        assertEquals(2, sink.allUploads.size());
    }

    @Test
    void sameDayCheckUsesConfiguredTimezone() {
        ZoneId losAngeles = ZoneId.of("America/Los_Angeles");
        JsonFileStateStore stateStore =
                new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");

        // 2026-12-22 15:30 in Los Angeles, 2026-12-22 in UTC.
        service(stateStore, sink, Clock.fixed(Instant.parse("2026-12-22T23:30:00Z"), ZoneOffset.UTC),
                0, losAngeles, "asset-a").run(false);
        // 2026-12-22 17:00 in Los Angeles, already 2026-12-23 in UTC.
        CuratorRunResult sameLocalDay = service(
                stateStore, sink, Clock.fixed(Instant.parse("2026-12-23T01:00:00Z"), ZoneOffset.UTC),
                0, losAngeles, "asset-a").run(false);

        assertTrue(sameLocalDay.alreadyRanToday());
        assertEquals(1, sink.allUploads.size());

        // 2026-12-23 01:00 in Los Angeles.
        CuratorRunResult nextLocalDay = service(
                stateStore, sink, Clock.fixed(Instant.parse("2026-12-23T09:00:00Z"), ZoneOffset.UTC),
                0, losAngeles, "asset-a").run(false);

        assertFalse(nextLocalDay.alreadyRanToday());
        assertEquals(2, sink.allUploads.size());
        assertEquals(LocalDate.of(2026, 12, 23), stateStore.load().lastSuccessfulRunDate());
    }

    @Test
    void balancesSameEveningAcrossYearsAndEnforcesSoftPerYearCap() {
        JsonFileStateStore stateStore =
                new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        List<ImmichAsset> assets = new ArrayList<>();
        for (int index = 0; index < 6; index++) {
            assets.add(datedAsset(
                    "a-evening-" + (index + 1),
                    LocalDateTime.of(2026, 12, 20, 18, 0).plusMinutes(index * 20L)));
        }
        assets.add(datedAsset("b-old-2025-1", LocalDateTime.of(2025, 12, 21, 10, 0)));
        assets.add(datedAsset("b-old-2025-2", LocalDateTime.of(2025, 12, 22, 10, 0)));
        assets.add(datedAsset("c-old-2024-1", LocalDateTime.of(2024, 12, 20, 10, 0)));
        SeasonalCuratorService service = serviceWithAssets(
                stateStore, sink, CLOCK, 4, 2, 1, assets);

        CuratorRunResult result = service.run(true);

        List<String> selectedIds = result.selectedAssets().stream()
                .map(scored -> scored.asset().id())
                .toList();
        assertEquals(
                List.of("a-evening-1", "a-evening-2", "b-old-2025-1", "c-old-2024-1"),
                selectedIds);
        assertFalse(selectedIds.contains("b-old-2025-2"));
        assertEquals(
                Set.of(2024, 2025, 2026),
                result.selectedAssets().stream()
                        .map(scored -> CaptureDates.resolve(scored.asset(), ZoneOffset.UTC).getYear())
                        .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void backfillsBatchWhenOnlyOneDayHasMatches() {
        JsonFileStateStore stateStore =
                new JsonFileStateStore(tempDir.resolve("data/state.json"), objectMapper);
        RecordingSink sink = new RecordingSink("recording");
        List<ImmichAsset> assets = new ArrayList<>();
        for (int index = 0; index < 6; index++) {
            assets.add(datedAsset(
                    "evening-" + (index + 1),
                    LocalDateTime.of(2026, 12, 20, 18, 0).plusMinutes(index * 20L)));
        }
        SeasonalCuratorService service = serviceWithAssets(
                stateStore, sink, CLOCK, 6, 2, 10, assets);

        CuratorRunResult result = service.run(true);

        assertEquals(
                List.of(
                        "evening-1",
                        "evening-2",
                        "evening-3",
                        "evening-4",
                        "evening-5",
                        "evening-6"),
                result.selectedAssets().stream().map(scored -> scored.asset().id()).toList());
    }

    private static ImmichAsset datedAsset(String id, LocalDateTime localDateTime) {
        return new ImmichAsset(
                id,
                "IMAGE",
                id + ".jpg",
                localDateTime.atZone(ZoneOffset.UTC).toInstant(),
                false,
                false,
                false,
                4000,
                3000,
                localDateTime);
    }

    private static ImmichAssetSource sourceWithDownloads(
            Set<String> downloadableIds, String... assetIds) {
        List<ImmichAsset> assetList = assetsFor(assetIds);
        return new ImmichAssetSource() {
            @Override
            public List<ImmichAsset> fetchAssets() {
                return assetList;
            }

            @Override
            public Optional<byte[]> downloadOriginal(String assetId) {
                if (!downloadableIds.contains(assetId)) {
                    return Optional.empty();
                }
                return Optional.of(("image-" + assetId).getBytes(StandardCharsets.UTF_8));
            }
        };
    }

    private static List<ImmichAsset> assetsFor(String... assetIds) {
        List<ImmichAsset> assets = new ArrayList<>();
        for (int index = 0; index < assetIds.length; index++) {
            String id = assetIds[index];
            assets.add(new ImmichAsset(
                    id,
                    "IMAGE",
                    id + ".jpg",
                    Instant.parse("2025-12-22T10:00:00Z").plusSeconds(index * 3600L),
                    false,
                    false,
                    false,
                    4000,
                    3000));
        }
        return List.copyOf(assets);
    }

    private SeasonalCuratorService serviceWithSource(
            CuratorStateStore stateStore,
            FrameSink sink,
            Clock clock,
            ImmichAssetSource source) {
        return new SeasonalCuratorService(
                source,
                SCORER,
                new SeriesDeduplicator(10, 1, ZoneOffset.UTC),
                new CooldownFilter(30),
                stateStore,
                sink,
                10,
                ZoneOffset.UTC,
                3,
                10,
                14,
                clock);
    }

    private SeasonalCuratorService serviceWithAssets(
            CuratorStateStore stateStore,
            FrameSink sink,
            Clock clock,
            int batchSize,
            int maxPerDay,
            int maxPerYear,
            List<ImmichAsset> assets) {
        ImmichAssetSource source = () -> assets;
        return new SeasonalCuratorService(
                source,
                SCORER,
                new SeriesDeduplicator(10, 1, ZoneOffset.UTC),
                new CooldownFilter(30),
                stateStore,
                sink,
                batchSize,
                ZoneOffset.UTC,
                maxPerDay,
                maxPerYear,
                clock);
    }

    private SeasonalCuratorService serviceWithScorer(
            CuratorStateStore stateStore,
            FrameSink sink,
            Clock clock,
            int batchSize,
            TimeWindowScorer scorer,
            ImmichAssetSource source) {
        return new SeasonalCuratorService(
                source,
                scorer,
                new SeriesDeduplicator(10, 1, ZoneOffset.UTC),
                new CooldownFilter(30),
                stateStore,
                sink,
                batchSize,
                ZoneOffset.UTC,
                3,
                10,
                clock);
    }

    private SeasonalCuratorService service(
            CuratorStateStore stateStore, FrameSink sink, Clock clock, String... assetIds) {
        return service(stateStore, sink, clock, 30, ZoneOffset.UTC, assetIds);
    }

    private SeasonalCuratorService service(
            CuratorStateStore stateStore,
            FrameSink sink,
            Clock clock,
            int cooldownDays,
            ZoneId zone,
            String... assetIds) {
        ImmichAssetSource source = () -> assetsFor(assetIds);
        return new SeasonalCuratorService(
                source,
                SCORER,
                new SeriesDeduplicator(10, 1, zone),
                new CooldownFilter(cooldownDays),
                stateStore,
                sink,
                10,
                zone,
                clock);
    }

    private static final class BlockingSink implements FrameSink {

        private final FrameSink delegate;
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        private BlockingSink(FrameSink delegate) {
            this.delegate = delegate;
        }

        @Override
        public String id() {
            return delegate.id();
        }

        @Override
        public boolean confirmsUploads() {
            return delegate.confirmsUploads();
        }

        @Override
        public FrameSyncResult sync(FrameBatch batch, boolean dryRun, Consumer<FrameUpload> onUploaded) {
            if (!dryRun) {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to release sink");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while waiting to release sink", interrupted);
                }
            }
            return delegate.sync(batch, dryRun, onUploaded);
        }

        @Override
        public Optional<String> findSinkAssetId(String immichAssetId) {
            return delegate.findSinkAssetId(immichAssetId);
        }

        @Override
        public FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun) {
            return delegate.cleanup(trackedAssetIds, dryRun);
        }
    }

    private static final class RecordingSink implements FrameSink {

        private final String id;
        private final AtomicInteger sequence = new AtomicInteger();
        private final Map<String, String> storedBySinkAssetId = new LinkedHashMap<>();
        private final List<String> stored = new ArrayList<>();
        private final List<FrameUpload> allUploads = new ArrayList<>();
        private boolean reportViaCallback = true;
        private boolean reportInResult = true;
        private boolean throwOnCleanup;
        private String failAfterUploadingAssetId;

        private RecordingSink(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public FrameSyncResult sync(FrameBatch batch, boolean dryRun, Consumer<FrameUpload> onUploaded) {
            Objects.requireNonNull(onUploaded, "onUploaded");
            if (dryRun) {
                return new FrameSyncResult(id, true, false, batch.assetIds());
            }
            Map<String, String> resultIds = new LinkedHashMap<>();
            for (FrameAsset asset : batch.assets()) {
                String sinkAssetId = id + "-item-" + sequence.incrementAndGet();
                FrameUpload upload = new FrameUpload(asset.assetId(), sinkAssetId);
                allUploads.add(upload);
                stored.add(sinkAssetId);
                storedBySinkAssetId.put(sinkAssetId, asset.assetId());
                resultIds.put(asset.assetId(), sinkAssetId);
                if (reportViaCallback) {
                    onUploaded.accept(upload);
                }
                if (asset.assetId().equals(failAfterUploadingAssetId)) {
                    throw new IllegalStateException("Simulated partial upload failure");
                }
            }
            return new FrameSyncResult(
                    id,
                    false,
                    true,
                    batch.assetIds(),
                    reportInResult ? Map.copyOf(resultIds) : Map.of());
        }

        @Override
        public Optional<String> findSinkAssetId(String immichAssetId) {
            return storedBySinkAssetId.entrySet().stream()
                    .filter(entry -> entry.getValue().equals(immichAssetId))
                    .map(Map.Entry::getKey)
                    .findFirst();
        }

        @Override
        public FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun) {
            if (throwOnCleanup) {
                throw new IllegalStateException("Simulated cleanup failure");
            }
            List<String> removed = stored.stream()
                    .filter(trackedAssetIds::contains)
                    .sorted()
                    .toList();
            if (dryRun) {
                return new FrameCleanupResult(id, true, false, removed);
            }
            stored.removeAll(removed);
            removed.forEach(storedBySinkAssetId::remove);
            return new FrameCleanupResult(id, false, true, removed);
        }

        private void addManualItem(String immichAssetId, String sinkAssetId) {
            stored.add(sinkAssetId);
            storedBySinkAssetId.put(sinkAssetId, immichAssetId);
        }
    }

    private static final class FailingOnceStateStore implements CuratorStateStore {

        private final CuratorStateStore delegate;
        private final int failOnSaveNumber;
        private final AtomicInteger saveCalls = new AtomicInteger();
        private boolean failed;

        private FailingOnceStateStore(CuratorStateStore delegate, int failOnSaveNumber) {
            this.delegate = delegate;
            this.failOnSaveNumber = failOnSaveNumber;
        }

        @Override
        public CuratorState load() {
            return delegate.load();
        }

        @Override
        public void save(CuratorState state, boolean dryRun) {
            if (!dryRun && saveCalls.incrementAndGet() == failOnSaveNumber && !failed) {
                failed = true;
                throw new UncheckedIOException(
                        new IOException("Simulated state save failure"));
            }
            delegate.save(state, dryRun);
        }

        @Override
        public RunLock acquireLock() {
            return delegate.acquireLock();
        }
    }
}
