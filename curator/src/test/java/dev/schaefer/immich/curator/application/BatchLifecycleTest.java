package dev.schaefer.immich.curator.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.adapters.sink.LocalStagingSink;
import dev.schaefer.immich.curator.adapters.state.JsonFileStateStore;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.PendingUpload;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.domain.UploadedAsset;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchResultItem;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.CleanupStatus;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.manifest.ItemStatus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class BatchLifecycleTest {

    private static final Instant DAY1 = Instant.parse("2026-12-22T12:00:00Z");
    private static final Instant DAY2 = Instant.parse("2026-12-23T12:00:00Z");
    private static final Instant UPLOADED_AT = Instant.parse("2026-12-22T12:05:00Z");
    private static final Instant RETRY_UPLOADED_AT = Instant.parse("2026-12-22T12:15:00Z");
    private static final TimeWindowScorer SCORER = (candidates, now) ->
            candidates.stream().map(asset -> new ScoredAsset(asset, 1.0)).toList();

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private int fixtureCounter;

    @Test
    void missingResultBlocksNewBatchWithoutDownloadingOrReplacingManifest() throws IOException {
        Fixture fixture = fixture("asset-a");
        CuratorRunResult first = fixture.service(DAY1, 1).run(false);
        assertTrue(first.syncResult().applied());
        String batchId = manifestBatchId(fixture.stagingDir);
        String manifestBefore = Files.readString(fixture.stagingDir.resolve("manifest.json"));
        int downloadsBefore = fixture.source.downloadCalls.size();

        CuratorRunResult blocked = fixture.service(DAY2, 1).run(false);

        assertTrue(blocked.skippedDueToOpenBatch());
        assertEquals(batchId, blocked.openBatchId());
        assertTrue(blocked.selectedAssets().isEmpty());
        assertFalse(blocked.syncResult().applied());
        assertEquals(manifestBefore, Files.readString(fixture.stagingDir.resolve("manifest.json")));
        assertEquals(downloadsBefore, fixture.source.downloadCalls.size());
        CuratorState state = fixture.stateStore.load();
        assertEquals(1, state.pendingUploads().size());
        assertEquals(batchId, state.pendingUploads().get(0).batchId());
    }

    @Test
    void partialAndFailedResultsKeepBatchOpenWhileSuccessAndDiscardedCloseIt() throws IOException {
        Fixture fixture = fixture("asset-a");
        fixture.service(DAY1, 1).run(false);
        String batchId = manifestBatchId(fixture.stagingDir);

        writeResult(fixture.resultsDir, result(batchId, BatchStatus.PARTIAL, List.of()));
        assertTrue(fixture.service(DAY2, 1).run(false).skippedDueToOpenBatch());

        writeResult(fixture.resultsDir, result(batchId, BatchStatus.FAILED, List.of()));
        assertTrue(fixture.service(DAY2, 1).run(false).skippedDueToOpenBatch());

        writeResult(fixture.resultsDir, result(batchId, BatchStatus.SUCCESS, List.of()));
        CuratorRunResult afterSuccess = fixture.service(DAY2, 1).run(false);
        assertFalse(afterSuccess.skippedDueToOpenBatch());
        assertNotEquals(batchId, manifestBatchId(fixture.stagingDir));
    }

    @Test
    void discardedResultAndDiscardedStateMarkerCloseBatch() throws IOException {
        Fixture discardedResultFixture = fixture("asset-a");
        discardedResultFixture.service(DAY1, 1).run(false);
        String batchId = manifestBatchId(discardedResultFixture.stagingDir);
        writeResult(
                discardedResultFixture.resultsDir,
                result(batchId, BatchStatus.DISCARDED, List.of()));

        CuratorRunResult afterDiscardedResult = discardedResultFixture.service(DAY2, 1).run(false);

        assertFalse(afterDiscardedResult.skippedDueToOpenBatch());
        assertNotEquals(batchId, manifestBatchId(discardedResultFixture.stagingDir));

        Fixture markerFixture = fixture("asset-a");
        markerFixture.service(DAY1, 1).run(false);
        String markedBatchId = manifestBatchId(markerFixture.stagingDir);
        CuratorState state = markerFixture.stateStore.load();
        markerFixture.stateStore.save(
                new CuratorState(
                        state.lastShownAt(),
                        state.uploadedAssets(),
                        state.pendingUploads(),
                        state.lastSuccessfulRunDate(),
                        List.of(markedBatchId),
                        List.of()),
                false);

        CuratorRunResult afterMarker = markerFixture.service(DAY2, 1).run(false);

        assertFalse(afterMarker.skippedDueToOpenBatch());
        assertNotEquals(markedBatchId, manifestBatchId(markerFixture.stagingDir));
    }

    @Test
    void noManifestMeansNoOpenBatch() {
        Fixture fixture = fixture("asset-a");

        CuratorRunResult result = fixture.service(DAY1, 1).run(true);

        assertFalse(result.skippedDueToOpenBatch());
        assertTrue(result.dryRun());
        assertFalse(Files.exists(fixture.stateFile));
        assertFalse(Files.exists(fixture.stagingDir));
    }

    @Test
    void partialResultReconcilesOnlyConfirmedUploadsAndSuccessReconcilesRemaining() throws IOException {
        Fixture fixture = fixture("asset-a", "asset-b");
        fixture.service(DAY1, 1).run(false);
        String batchId = manifestBatchId(fixture.stagingDir);
        writeResult(
                fixture.resultsDir,
                new BatchResult(
                        BatchResult.CURRENT_SCHEMA_VERSION,
                        batchId,
                        BatchStatus.PARTIAL,
                        DAY1,
                        RETRY_UPLOADED_AT,
                        List.of(
                                new BatchResultItem(
                                        "asset-a",
                                        "local-a",
                                        "aura-a",
                                        ItemStatus.UPLOADED,
                                        1,
                                        null,
                                        DAY1,
                                        UPLOADED_AT),
                                new BatchResultItem(
                                        "asset-b",
                                        "local-b",
                                        null,
                                        ItemStatus.FAILED,
                                        3,
                                        "boom",
                                        DAY1,
                                        UPLOADED_AT))));

        CuratorRunResult blocked = fixture.service(DAY2, 1).run(false);

        assertTrue(blocked.skippedDueToOpenBatch());
        CuratorState afterPartial = fixture.stateStore.load();
        assertEquals(1, afterPartial.uploadedAssets().size());
        UploadedAsset confirmed = afterPartial.uploadedAssets().get(0);
        assertEquals("asset-a", confirmed.immichAssetId());
        assertEquals("aura-a", confirmed.sinkAssetId());
        assertEquals(batchId, confirmed.batchId());
        assertEquals(UPLOADED_AT, confirmed.uploadedAt());
        assertEquals(UPLOADED_AT, afterPartial.lastShownAt().get("asset-a"));
        assertFalse(afterPartial.lastShownAt().containsKey("asset-b"));
        assertEquals(
                List.of("asset-b"),
                afterPartial.pendingUploads().stream()
                        .map(PendingUpload::immichAssetId)
                        .toList());

        writeResult(
                fixture.resultsDir,
                new BatchResult(
                        BatchResult.CURRENT_SCHEMA_VERSION,
                        batchId,
                        BatchStatus.SUCCESS,
                        DAY1,
                        RETRY_UPLOADED_AT,
                        List.of(
                                new BatchResultItem(
                                        "asset-a",
                                        "local-a",
                                        "aura-a",
                                        ItemStatus.UPLOADED,
                                        1,
                                        null,
                                        DAY1,
                                        RETRY_UPLOADED_AT),
                                new BatchResultItem(
                                        "asset-b",
                                        "local-b",
                                        "aura-b",
                                        ItemStatus.UPLOADED,
                                        1,
                                        null,
                                        DAY1,
                                        RETRY_UPLOADED_AT))));

        CuratorRunResult afterSuccess = fixture.service(DAY2, 1).run(false);

        assertFalse(afterSuccess.skippedDueToOpenBatch());
        CuratorState afterRetry = fixture.stateStore.load();
        assertEquals(2, afterRetry.uploadedAssets().size());
        assertEquals(1, afterRetry.uploadedAssets().stream()
                .filter(asset -> asset.immichAssetId().equals("asset-a"))
                .count());
        UploadedAsset confirmedB = afterRetry.uploadedAssets().stream()
                .filter(asset -> asset.immichAssetId().equals("asset-b"))
                .findFirst()
                .orElseThrow();
        assertEquals("aura-b", confirmedB.sinkAssetId());
        assertEquals(RETRY_UPLOADED_AT, afterRetry.lastShownAt().get("asset-a"));
        assertEquals(RETRY_UPLOADED_AT, afterRetry.lastShownAt().get("asset-b"));
        assertTrue(afterRetry.pendingUploads().isEmpty());
        assertTrue(afterRetry.reconciledBatchIds().contains(batchId));
    }

    @Test
    void discardOpenBatchPersistsMarkerPreservesTrackingAndAllowsNewBatch() throws IOException {
        Fixture fixture = fixture("asset-a", "asset-b");
        fixture.service(DAY1, 1).run(false);
        String batchId = manifestBatchId(fixture.stagingDir);
        writeResult(
                fixture.resultsDir,
                new BatchResult(
                        BatchResult.CURRENT_SCHEMA_VERSION,
                        batchId,
                        BatchStatus.PARTIAL,
                        DAY1,
                        UPLOADED_AT,
                        List.of(
                                new BatchResultItem(
                                        "asset-a",
                                        "local-a",
                                        "aura-a",
                                        ItemStatus.UPLOADED,
                                        1,
                                        null,
                                        DAY1,
                                        UPLOADED_AT),
                                new BatchResultItem(
                                        "asset-b",
                                        "local-b",
                                        null,
                                        ItemStatus.FAILED,
                                        3,
                                        "boom",
                                        DAY1,
                                        UPLOADED_AT))));
        Path sidecarState = tempDir.resolve("state/sidecar/state.json");
        Files.createDirectories(sidecarState.getParent());
        String sidecarStateBefore = "{\"trackedAssets\":[\"aura-a\"]}";
        Files.writeString(sidecarState, sidecarStateBefore);

        CuratorRunResult result = fixture.service(DAY2, 1).run(false, false, true);

        assertFalse(result.skippedDueToOpenBatch());
        assertTrue(result.syncResult().applied());
        String newBatchId = manifestBatchId(fixture.stagingDir);
        assertNotEquals(batchId, newBatchId);
        CuratorState state = fixture.stateStore.load();
        assertTrue(state.discardedBatchIds().contains(batchId));
        assertFalse(state.discardedBatchIds().contains(newBatchId));
        assertTrue(state.uploadedAssets().stream()
                .anyMatch(asset -> asset.immichAssetId().equals("asset-a")
                        && asset.sinkAssetId().equals("aura-a")));
        assertEquals(UPLOADED_AT, state.lastShownAt().get("asset-a"));
        assertEquals(sidecarStateBefore, Files.readString(sidecarState));
        BatchResult discarded = fixture.findResult(batchId).orElseThrow();
        assertEquals(BatchStatus.DISCARDED, discarded.status());
        assertEquals(CleanupStatus.SKIPPED, discarded.cleanupStatus());
        assertEquals(2, discarded.items().size());
        assertEquals(ItemStatus.UPLOADED, discarded.items().get(0).status());
        assertEquals("aura-a", discarded.items().get(0).sinkAssetId());
        assertEquals(ItemStatus.FAILED, discarded.items().get(1).status());

        CuratorRunResult blockedOnNewBatch = fixture.service(DAY2, 1).run(false);
        assertTrue(blockedOnNewBatch.skippedDueToOpenBatch());
        assertEquals(newBatchId, blockedOnNewBatch.openBatchId());

        CuratorRunResult noOpDiscard = fixture.service(DAY2, 1).run(true, false, true);
        assertFalse(noOpDiscard.skippedDueToOpenBatch());
        assertTrue(noOpDiscard.dryRun());
        assertFalse(Files.exists(fixture.stateFile.resolveSibling("state.json.tmp")));
    }

    @Test
    void discardOpenBatchWritesDiscardedResultEvenWhenNoResultExists() throws IOException {
        Fixture fixture = fixture("asset-a");
        fixture.service(DAY1, 1).run(false);
        String batchId = manifestBatchId(fixture.stagingDir);
        assertTrue(fixture.findResult(batchId).isEmpty());

        CuratorRunResult result = fixture.service(DAY2, 1).run(false, false, true);

        assertFalse(result.skippedDueToOpenBatch());
        assertNotEquals(batchId, manifestBatchId(fixture.stagingDir));
        BatchResult discarded = fixture.findResult(batchId).orElseThrow();
        assertEquals(BatchStatus.DISCARDED, discarded.status());
        assertEquals(CleanupStatus.SKIPPED, discarded.cleanupStatus());
        assertTrue(discarded.startedAt() != null);
        assertTrue(discarded.finishedAt() != null);
        assertTrue(discarded.items().isEmpty());
        assertTrue(fixture.stateStore.load().discardedBatchIds().contains(batchId));
    }

    @Test
    void discardFlagIsSafeNoOpWhenNoBatchIsOpen() {
        Fixture fixture = fixture("asset-a");

        CuratorRunResult result = fixture.service(DAY1, 1).run(false, false, true);

        assertFalse(result.skippedDueToOpenBatch());
        assertTrue(result.syncResult().applied());
        assertTrue(fixture.stateStore.load().discardedBatchIds().isEmpty());
    }

    @Test
    void retentionPrunesOnlyAfterSuccessfulResultAndKeepsConfiguredSuccessfulBatches()
            throws IOException {
        Fixture fixture = fixture("asset-a");
        fixture.service(DAY1, 1).run(false);
        String currentBatchId = manifestBatchId(fixture.stagingDir);
        Path batches = fixture.stagingDir.resolve("batches");
        createBatchDirectory(batches, "old-1");
        createBatchDirectory(batches, "old-2");
        Files.writeString(batches.resolve("stray.txt"), "keep");
        writeResult(
                fixture.resultsDir,
                result(
                        "old-1",
                        BatchStatus.SUCCESS,
                        List.of(),
                        DAY1.minusSeconds(7200)));
        writeResult(
                fixture.resultsDir,
                result(
                        "old-2",
                        BatchStatus.SUCCESS,
                        List.of(),
                        DAY1.minusSeconds(3600)));
        writeResult(fixture.resultsDir, result(currentBatchId, BatchStatus.PARTIAL, List.of()));

        assertTrue(fixture.service(DAY2, 1).run(false).skippedDueToOpenBatch());
        assertTrue(Files.isDirectory(batches.resolve("old-1")));
        assertTrue(Files.isDirectory(batches.resolve("old-2")));

        writeResult(fixture.resultsDir, result(currentBatchId, BatchStatus.SUCCESS, List.of()));
        CuratorRunResult sameDaySkip = fixture.service(DAY1, 1).run(false);

        assertTrue(sameDaySkip.alreadyRanToday());
        assertFalse(Files.exists(batches.resolve("old-1")));
        assertFalse(Files.exists(batches.resolve("old-2")));
        assertTrue(Files.isDirectory(batches.resolve(currentBatchId)));
        assertEquals("keep", Files.readString(batches.resolve("stray.txt")));
        assertTrue(Files.isRegularFile(fixture.stagingDir.resolve("manifest.json")));
    }

    @Test
    void retentionCountKeepsNewestSuccessfulBatchDirectories() throws IOException {
        Fixture fixture = fixture("asset-a");
        fixture.service(DAY1, 1).run(false);
        String currentBatchId = manifestBatchId(fixture.stagingDir);
        Path batches = fixture.stagingDir.resolve("batches");
        createBatchDirectory(batches, "old-1");
        createBatchDirectory(batches, "old-2");
        createBatchDirectory(batches, "old-3");
        writeResult(
                fixture.resultsDir,
                result("old-1", BatchStatus.SUCCESS, List.of(), DAY1.minusSeconds(10800)));
        writeResult(
                fixture.resultsDir,
                result("old-2", BatchStatus.SUCCESS, List.of(), DAY1.minusSeconds(7200)));
        writeResult(
                fixture.resultsDir,
                result("old-3", BatchStatus.SUCCESS, List.of(), DAY1.minusSeconds(3600)));
        writeResult(fixture.resultsDir, result(currentBatchId, BatchStatus.SUCCESS, List.of()));

        fixture.service(DAY1, 2).run(false);

        assertFalse(Files.exists(batches.resolve("old-1")));
        assertFalse(Files.exists(batches.resolve("old-2")));
        assertTrue(Files.isDirectory(batches.resolve("old-3")));
        assertTrue(Files.isDirectory(batches.resolve(currentBatchId)));
    }

    @Test
    void sameDayDiscardAllowsNewBatchImmediately() throws IOException {
        Fixture fixture = fixture("asset-a");
        CuratorRunResult first = fixture.service(DAY1, 1).run(false);
        assertTrue(first.syncResult().applied());
        String batchId = manifestBatchId(fixture.stagingDir);
        writeResult(fixture.resultsDir, result(batchId, BatchStatus.PARTIAL, List.of()));

        CuratorRunResult discarded = fixture.service(DAY1, 1).run(false, false, true);

        assertFalse(discarded.skippedDueToOpenBatch());
        assertFalse(discarded.alreadyRanToday());
        assertTrue(discarded.syncResult().applied());
        String newBatchId = manifestBatchId(fixture.stagingDir);
        assertNotEquals(batchId, newBatchId);
        assertEquals(BatchStatus.DISCARDED, fixture.findResult(batchId).orElseThrow().status());
        assertTrue(fixture.stateStore.load().discardedBatchIds().contains(batchId));
    }

    @Test
    void dryRunResultIsTreatedAsOpenAndNotReconciled() throws IOException {
        Fixture fixture = fixture("asset-a");
        fixture.service(DAY1, 1).run(false);
        String batchId = manifestBatchId(fixture.stagingDir);
        writeResult(
                fixture.resultsDir,
                new BatchResult(
                        BatchResult.CURRENT_SCHEMA_VERSION,
                        batchId,
                        BatchStatus.SUCCESS,
                        DAY1,
                        DAY1,
                        List.of(new BatchResultItem(
                                "asset-a",
                                "local-a",
                                "aura-a",
                                ItemStatus.UPLOADED,
                                1,
                                null,
                                DAY1,
                                UPLOADED_AT)),
                        CleanupStatus.SKIPPED,
                        null,
                        true));
        CuratorState before = fixture.stateStore.load();

        CuratorRunResult blocked = fixture.service(DAY2, 1).run(false);

        assertTrue(blocked.skippedDueToOpenBatch());
        assertEquals(batchId, blocked.openBatchId());
        CuratorState after = fixture.stateStore.load();
        assertTrue(after.uploadedAssets().isEmpty());
        assertFalse(after.lastShownAt().containsKey("asset-a"));
        assertTrue(after.pendingUploads().size() == before.pendingUploads().size());
    }

    @Test
    void dryRunSuccessDoesNotCountForSuccessfulStagingRetention() throws IOException {
        Fixture fixture = fixture("asset-a");
        fixture.service(DAY1, 1).run(false);
        String currentBatchId = manifestBatchId(fixture.stagingDir);
        writeResult(fixture.resultsDir, result(currentBatchId, BatchStatus.SUCCESS, List.of()));
        Path batches = fixture.stagingDir.resolve("batches");
        createBatchDirectory(batches, "old-real");
        createBatchDirectory(batches, "old-dry");
        writeResult(
                fixture.resultsDir,
                result("old-real", BatchStatus.SUCCESS, List.of(), DAY1.minusSeconds(7200)));
        writeResult(
                fixture.resultsDir,
                new BatchResult(
                        BatchResult.CURRENT_SCHEMA_VERSION,
                        "old-dry",
                        BatchStatus.SUCCESS,
                        DAY1.minusSeconds(1800),
                        DAY1.minusSeconds(3600),
                        List.of(),
                        CleanupStatus.SKIPPED,
                        null,
                        true));

        CuratorRunResult result = fixture.service(DAY1, 2).run(false);

        assertTrue(result.alreadyRanToday());
        // Current batch plus the newest real successful batch are retained; dry-run is ignored.
        assertTrue(Files.isDirectory(batches.resolve(currentBatchId)));
        assertTrue(Files.isDirectory(batches.resolve("old-real")));
        assertFalse(Files.exists(batches.resolve("old-dry")));
    }

    @Test
    void dryRunDoesNotReconcilePruneDiscardOrWriteState() throws IOException {
        Fixture fixture = fixture("asset-a");
        fixture.service(DAY1, 1).run(false);
        String batchId = manifestBatchId(fixture.stagingDir);
        Path batches = fixture.stagingDir.resolve("batches");
        createBatchDirectory(batches, "old-1");
        writeResult(
                fixture.resultsDir,
                result("old-1", BatchStatus.SUCCESS, List.of(), DAY1.minusSeconds(3600)));
        writeResult(
                fixture.resultsDir,
                result(
                        batchId,
                        BatchStatus.PARTIAL,
                        List.of(new BatchResultItem(
                                "asset-a",
                                "local-a",
                                "aura-a",
                                ItemStatus.UPLOADED,
                                1,
                                null,
                                DAY1,
                                UPLOADED_AT))));
        CuratorState stateBefore = fixture.stateStore.load();
        String stateJsonBefore = Files.readString(fixture.stateFile);

        CuratorRunResult result = fixture.service(DAY2, 1).run(true, false, true);

        assertFalse(result.skippedDueToOpenBatch());
        assertTrue(Files.isDirectory(batches.resolve("old-1")));
        assertEquals(stateBefore, fixture.stateStore.load());
        assertEquals(stateJsonBefore, Files.readString(fixture.stateFile));
        BatchResult resultAfterDryRun = fixture.findResult(batchId).orElseThrow();
        assertEquals(BatchStatus.PARTIAL, resultAfterDryRun.status());
    }

    private Fixture fixture(String... assetIds) {
        List<ImmichAsset> assets = new ArrayList<>();
        for (int index = 0; index < assetIds.length; index++) {
            assets.add(new ImmichAsset(
                    assetIds[index],
                    "IMAGE",
                    assetIds[index] + ".jpg",
                    Instant.parse("2025-12-22T10:00:00Z").plusSeconds(index * 3600L),
                    false,
                    false,
                    false,
                    4000,
                    3000));
        }
        Path root = tempDir.resolve("fixture-" + (++fixtureCounter));
        Path stateFile = root.resolve("state/curator/state.json");
        Path stagingDir = root.resolve("staging");
        Path resultsDir = root.resolve("state/results");
        FakeSource source = new FakeSource(assets);
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        LocalStagingSink sink = new LocalStagingSink(stagingDir, objectMapper, source);
        return new Fixture(
                stateFile, stagingDir, resultsDir, source, stateStore, sink);
    }

    private static String manifestBatchId(Path stagingDir) {
        return new ManifestReader().readAndValidate(stagingDir).batchId();
    }

    private static BatchResult result(String batchId, BatchStatus status, List<BatchResultItem> items) {
        return new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                batchId,
                status,
                DAY1,
                DAY1,
                items);
    }

    private static BatchResult result(
            String batchId, BatchStatus status, List<BatchResultItem> items, Instant finishedAt) {
        return new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                batchId,
                status,
                finishedAt.minusSeconds(60),
                finishedAt,
                items);
    }

    private void writeResult(Path resultsDir, BatchResult result) throws IOException {
        Files.createDirectories(resultsDir);
        Files.writeString(
                resultsDir.resolve(result.batchId() + ".json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(result),
                StandardCharsets.UTF_8);
    }

    private static void createBatchDirectory(Path batches, String batchId) throws IOException {
        Path directory = batches.resolve(batchId);
        Files.createDirectories(directory);
        Files.writeString(directory.resolve("asset.jpg"), "bytes-" + batchId);
    }

    private final class Fixture {

        private final Path stateFile;
        private final Path stagingDir;
        private final Path resultsDir;
        private final FakeSource source;
        private final JsonFileStateStore stateStore;
        private final LocalStagingSink sink;

        private Fixture(
                Path stateFile,
                Path stagingDir,
                Path resultsDir,
                FakeSource source,
                JsonFileStateStore stateStore,
                LocalStagingSink sink) {
            this.stateFile = stateFile;
            this.stagingDir = stagingDir;
            this.resultsDir = resultsDir;
            this.source = source;
            this.stateStore = stateStore;
            this.sink = sink;
        }

        private Optional<BatchResult> findResult(String batchId) {
            return dev.schaefer.immich.manifest.BatchResultFiles.find(
                    resultsDir, batchId, new ObjectMapper());
        }

        private SeasonalCuratorService service(Instant now, int retention) {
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
                    Clock.fixed(now, ZoneOffset.UTC),
                    stagingDir,
                    resultsDir,
                    retention);
        }
    }

    private static final class FakeSource implements ImmichAssetSource {

        private final List<ImmichAsset> assets;
        private final List<String> downloadCalls = new ArrayList<>();

        private FakeSource(List<ImmichAsset> assets) {
            this.assets = List.copyOf(assets);
        }

        @Override
        public List<ImmichAsset> fetchAssets() {
            return assets;
        }

        @Override
        public Optional<byte[]> downloadOriginal(String assetId) {
            downloadCalls.add(assetId);
            return Optional.of(("image-" + assetId).getBytes(StandardCharsets.UTF_8));
        }
    }
}
