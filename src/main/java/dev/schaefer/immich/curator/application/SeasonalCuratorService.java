package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.FrameAsset;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.domain.UploadedAsset;
import dev.schaefer.immich.curator.ports.CuratorStateStore;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@ApplicationScoped
public class SeasonalCuratorService {

    private final ImmichAssetSource assetSource;
    private final TimeWindowScorer scorer;
    private final Deduplicator deduplicator;
    private final CooldownPolicy cooldownPolicy;
    private final CuratorStateStore stateStore;
    private final FrameSink frameSink;
    private final Clock clock;
    private final int batchSize;

    @Inject
    public SeasonalCuratorService(
            ImmichAssetSource assetSource,
            TimeWindowScorer scorer,
            Deduplicator deduplicator,
            CooldownPolicy cooldownPolicy,
            CuratorStateStore stateStore,
            FrameSink frameSink,
            CuratorConfig config,
            Clock clock) {
        this(
                assetSource,
                scorer,
                deduplicator,
                cooldownPolicy,
                stateStore,
                frameSink,
                config.batchSize(),
                clock);
    }

    public SeasonalCuratorService(
            ImmichAssetSource assetSource,
            TimeWindowScorer scorer,
            Deduplicator deduplicator,
            CooldownPolicy cooldownPolicy,
            CuratorStateStore stateStore,
            FrameSink frameSink,
            int batchSize,
            Clock clock) {
        this.assetSource = Objects.requireNonNull(assetSource, "assetSource");
        this.scorer = Objects.requireNonNull(scorer, "scorer");
        this.deduplicator = Objects.requireNonNull(deduplicator, "deduplicator");
        this.cooldownPolicy = Objects.requireNonNull(cooldownPolicy, "cooldownPolicy");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.frameSink = Objects.requireNonNull(frameSink, "frameSink");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1");
        }
        this.batchSize = batchSize;
    }

    public CuratorRunResult run() {
        return run(true);
    }

    public CuratorRunResult run(boolean dryRun) {
        if (dryRun) {
            return runUnlocked(true);
        }
        try (CuratorStateStore.RunLock ignored = stateStore.acquireLock()) {
            return runUnlocked(false);
        }
    }

    private CuratorRunResult runUnlocked(boolean dryRun) {
        Instant now = clock.instant();
        CuratorState state = stateStore.load();
        List<ScoredAsset> selected = select(assetSource.fetchAssets(), state, now).stream()
                .limit(batchSize)
                .toList();
        List<FrameAsset> assets = selected.stream()
                .map(scored -> new FrameAsset(
                        scored.asset().id(),
                        scored.asset().fileName(),
                        scored.asset().takenAt()))
                .toList();
        FrameSyncResult syncResult = frameSink.sync(new FrameBatch(assets, now), dryRun);
        if (syncResult.applied()) {
            stateStore.save(nextState(state, selected, syncResult, now), dryRun);
        }
        return new CuratorRunResult(selected, syncResult, dryRun);
    }

    public List<ScoredAsset> select(List<ImmichAsset> candidates, Instant now) {
        return select(candidates, stateStore.load(), now);
    }

    private List<ScoredAsset> select(List<ImmichAsset> candidates, CuratorState state, Instant now) {
        List<ScoredAsset> scored = scorer.score(candidates, now);
        List<ScoredAsset> deduplicated = deduplicator.deduplicate(scored);
        return cooldownPolicy.filterAvailable(state, deduplicated, now).stream()
                .sorted(Comparator.comparingDouble(ScoredAsset::score)
                        .reversed()
                        .thenComparing((ScoredAsset scoredAsset) -> scoredAsset.asset().id()))
                .toList();
    }

    private static CuratorState nextState(
            CuratorState state,
            List<ScoredAsset> selected,
            FrameSyncResult syncResult,
            Instant now) {
        Map<String, Instant> lastShownAt = new HashMap<>(state.lastShownAt());
        Map<String, UploadedAsset> uploadedAssets = new HashMap<>(state.uploadedAssets());
        String batchId = syncResult.sinkId() + "-" + now.toEpochMilli();
        for (ScoredAsset scored : selected) {
            String immichAssetId = scored.asset().id();
            lastShownAt.put(immichAssetId, now);
            uploadedAssets.put(immichAssetId, new UploadedAsset(
                    syncResult.sinkAssetIdFor(immichAssetId), batchId, now));
        }
        return new CuratorState(lastShownAt, uploadedAssets);
    }
}
