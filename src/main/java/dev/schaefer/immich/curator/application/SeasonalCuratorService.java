package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.FrameAsset;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.ports.CuratorStateStore;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

public class SeasonalCuratorService {

    private final ImmichAssetSource assetSource;
    private final TimeWindowScorer scorer;
    private final Deduplicator deduplicator;
    private final CooldownPolicy cooldownPolicy;
    private final CuratorStateStore stateStore;
    private final FrameSink frameSink;
    private final int batchSize;

    public SeasonalCuratorService(
            ImmichAssetSource assetSource,
            TimeWindowScorer scorer,
            Deduplicator deduplicator,
            CooldownPolicy cooldownPolicy,
            CuratorStateStore stateStore,
            FrameSink frameSink,
            int batchSize) {
        this.assetSource = Objects.requireNonNull(assetSource, "assetSource");
        this.scorer = Objects.requireNonNull(scorer, "scorer");
        this.deduplicator = Objects.requireNonNull(deduplicator, "deduplicator");
        this.cooldownPolicy = Objects.requireNonNull(cooldownPolicy, "cooldownPolicy");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.frameSink = Objects.requireNonNull(frameSink, "frameSink");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1");
        }
        this.batchSize = batchSize;
    }

    public CuratorRunResult run(Instant now) {
        return run(now, true);
    }

    public CuratorRunResult run(Instant now, boolean dryRun) {
        List<ScoredAsset> selected = select(assetSource.fetchAssets(), now).stream()
                .limit(batchSize)
                .toList();
        List<FrameAsset> assets = selected.stream()
                .map(scored -> new FrameAsset(
                        scored.asset().id(),
                        scored.asset().fileName(),
                        scored.asset().takenAt()))
                .toList();
        FrameSyncResult syncResult = frameSink.sync(new FrameBatch(assets, now), dryRun);
        return new CuratorRunResult(selected, syncResult, dryRun);
    }

    public List<ScoredAsset> select(List<ImmichAsset> candidates, Instant now) {
        CuratorState state = stateStore.load();
        List<ScoredAsset> scored = scorer.score(candidates, now);
        List<ScoredAsset> unique = deduplicator.deduplicate(scored);
        return cooldownPolicy.filterAvailable(state, unique, now);
    }

    public FrameSyncResult sync(List<FrameAsset> assets, Instant now, boolean dryRun) {
        return frameSink.sync(new FrameBatch(assets, now), dryRun);
    }
}
