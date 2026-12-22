package dev.schaefer.immich.curator.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.adapters.sink.LocalStagingSink;
import dev.schaefer.immich.curator.adapters.state.JsonFileStateStore;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class SeasonalCuratorServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ImmichAssetSource source = () -> List.of(
            new ImmichAsset(
                    "asset-a", "IMAGE", "a.jpg", Instant.parse("2025-12-22T10:00:00Z"),
                    false, false, false, 4000, 3000));
    private final TimeWindowScorer scorer = (candidates, now) ->
            candidates.stream().map(asset -> new ScoredAsset(asset, 1.0)).toList();

    @Test
    void dryRunLeavesStateAndStagingUntouchedWhileLiveRunPersists() {
        Path stateFile = tempDir.resolve("data/state.json");
        Path stagingDirectory = tempDir.resolve("staging");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        LocalStagingSink sink = new LocalStagingSink(stagingDirectory, objectMapper);
        SeasonalCuratorService service = service(stateStore, sink);

        CuratorRunResult dryRun = service.run(true);

        assertFalse(dryRun.syncResult().applied());
        assertFalse(Files.exists(stateFile));
        assertFalse(Files.exists(stagingDirectory));

        CuratorRunResult liveRun = service.run(false);

        assertTrue(liveRun.syncResult().applied());
        assertTrue(Files.isRegularFile(stateFile));
        assertTrue(Files.isRegularFile(stagingDirectory.resolve("manifest.json")));
        CuratorState state = stateStore.load();
        assertEquals(NOW, state.lastShownAt().get("asset-a"));
        assertEquals("asset-a", state.uploadedAssets().get("asset-a").sinkAssetId());
    }

    @Test
    void secondLiveRunIsRejectedWhileFirstHoldsLock() throws Exception {
        Path stateFile = tempDir.resolve("data/state.json");
        Path stagingDirectory = tempDir.resolve("staging");
        JsonFileStateStore stateStore = new JsonFileStateStore(stateFile, objectMapper);
        BlockingSink sink = new BlockingSink(new LocalStagingSink(stagingDirectory, objectMapper));
        SeasonalCuratorService service = service(stateStore, sink);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<CuratorRunResult> firstRun = executor.submit(() -> service.run(false));
            assertTrue(sink.entered.await(5, TimeUnit.SECONDS));

            assertThrows(IllegalStateException.class, () -> service.run(false));

            CuratorRunResult dryRun = service.run(true);
            assertFalse(dryRun.syncResult().applied());

            sink.release.countDown();
            assertTrue(firstRun.get(5, TimeUnit.SECONDS).syncResult().applied());
            assertEquals("asset-a", stateStore.load().uploadedAssets().get("asset-a").sinkAssetId());
        } finally {
            sink.release.countDown();
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    private SeasonalCuratorService service(JsonFileStateStore stateStore, FrameSink sink) {
        return new SeasonalCuratorService(
                source,
                scorer,
                new SeriesDeduplicator(10, 1),
                new CooldownFilter(30),
                stateStore,
                sink,
                10,
                CLOCK);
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
        public FrameSyncResult sync(FrameBatch batch, boolean dryRun) {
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
            return delegate.sync(batch, dryRun);
        }

        @Override
        public FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun) {
            return delegate.cleanup(trackedAssetIds, dryRun);
        }
    }
}
