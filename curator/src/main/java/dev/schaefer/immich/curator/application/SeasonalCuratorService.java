package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.adapters.fs.BatchLifecycleFiles;
import dev.schaefer.immich.curator.config.BatchLifecycleConfig;
import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.CaptureDates;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.FrameAsset;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.PendingUpload;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.domain.UploadedAsset;
import dev.schaefer.immich.curator.ports.CuratorStateStore;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchResultItem;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.ManifestWindow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.File;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class SeasonalCuratorService {

    public static final int DEFAULT_WINDOW_DAYS = 14;

    private final ImmichAssetSource assetSource;
    private final TimeWindowScorer scorer;
    private final Deduplicator deduplicator;
    private final CooldownPolicy cooldownPolicy;
    private final CuratorStateStore stateStore;
    private final FrameSink frameSink;
    private final Clock clock;
    private final ZoneId zone;
    private final int batchSize;
    private final int maxPerDay;
    private final int maxPerYear;
    private final int windowDays;
    private final Optional<BatchLifecycleFiles> lifecycle;
    private final int stagingRetention;

    @Inject
    public SeasonalCuratorService(
            ImmichAssetSource assetSource,
            TimeWindowScorer scorer,
            Deduplicator deduplicator,
            CooldownPolicy cooldownPolicy,
            CuratorStateStore stateStore,
            FrameSink frameSink,
            CuratorConfig config,
            BatchLifecycleConfig lifecycleConfig,
            Clock clock) {
        this(
                assetSource,
                scorer,
                deduplicator,
                cooldownPolicy,
                stateStore,
                frameSink,
                config.batchSize(),
                ZoneId.of(config.timezone()),
                config.maxPerDay(),
                config.maxPerYear(),
                config.windowDays(),
                clock,
                config.stagingDir(),
                resolveSidecarResultsDir(config, lifecycleConfig.sidecarResultsDir()),
                lifecycleConfig.stagingRetention());
    }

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
                config,
                defaultLifecycleConfig(),
                clock);
    }

    private static Path resolveSidecarResultsDir(CuratorConfig config, Optional<Path> configured) {
        if (configured.isPresent()) {
            return configured.get();
        }
        Path stateFile = config.stateFile().toAbsolutePath().normalize();
        Path parent = stateFile.getParent();
        if (parent == null) {
            return Path.of(File.separator + "state", "results");
        }
        Path parentName = parent.getFileName();
        if (parentName != null
                && "curator".equals(parentName.toString())
                && parent.getParent() != null) {
            return parent.resolveSibling("results");
        }
        return parent.resolve("results");
    }

    private static BatchLifecycleConfig defaultLifecycleConfig() {
        return new BatchLifecycleConfig() {
            @Override
            public Optional<Path> sidecarResultsDir() {
                return Optional.empty();
            }

            @Override
            public int stagingRetention() {
                return 1;
            }
        };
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
        this(
                assetSource,
                scorer,
                deduplicator,
                cooldownPolicy,
                stateStore,
                frameSink,
                batchSize,
                ZoneOffset.UTC,
                BatchBalancer.DEFAULT_MAX_PER_DAY,
                BatchBalancer.DEFAULT_MAX_PER_YEAR,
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
            ZoneId zone,
            Clock clock) {
        this(
                assetSource,
                scorer,
                deduplicator,
                cooldownPolicy,
                stateStore,
                frameSink,
                batchSize,
                zone,
                BatchBalancer.DEFAULT_MAX_PER_DAY,
                BatchBalancer.DEFAULT_MAX_PER_YEAR,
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
            ZoneId zone,
            int maxPerDay,
            int maxPerYear,
            Clock clock) {
        this(
                assetSource,
                scorer,
                deduplicator,
                cooldownPolicy,
                stateStore,
                frameSink,
                batchSize,
                zone,
                maxPerDay,
                maxPerYear,
                DEFAULT_WINDOW_DAYS,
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
            ZoneId zone,
            int maxPerDay,
            int maxPerYear,
            int windowDays,
            Clock clock) {
        this(
                assetSource,
                scorer,
                deduplicator,
                cooldownPolicy,
                stateStore,
                frameSink,
                batchSize,
                zone,
                maxPerDay,
                maxPerYear,
                windowDays,
                clock,
                null,
                null,
                1);
    }

    public SeasonalCuratorService(
            ImmichAssetSource assetSource,
            TimeWindowScorer scorer,
            Deduplicator deduplicator,
            CooldownPolicy cooldownPolicy,
            CuratorStateStore stateStore,
            FrameSink frameSink,
            int batchSize,
            ZoneId zone,
            int maxPerDay,
            int maxPerYear,
            int windowDays,
            Clock clock,
            Path stagingDir,
            Path sidecarResultsDir,
            int stagingRetention) {
        this.assetSource = Objects.requireNonNull(assetSource, "assetSource");
        this.scorer = Objects.requireNonNull(scorer, "scorer");
        this.deduplicator = Objects.requireNonNull(deduplicator, "deduplicator");
        this.cooldownPolicy = Objects.requireNonNull(cooldownPolicy, "cooldownPolicy");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.frameSink = Objects.requireNonNull(frameSink, "frameSink");
        this.zone = Objects.requireNonNull(zone, "zone");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1");
        }
        if (windowDays < 0) {
            throw new IllegalArgumentException("windowDays must not be negative");
        }
        if (stagingRetention < 1) {
            throw new IllegalArgumentException("stagingRetention must be at least 1");
        }
        this.batchSize = batchSize;
        this.maxPerDay = maxPerDay;
        this.maxPerYear = maxPerYear;
        this.windowDays = windowDays;
        this.stagingRetention = stagingRetention;
        if (stagingDir != null && sidecarResultsDir != null) {
            this.lifecycle = Optional.of(new BatchLifecycleFiles(
                    stagingDir, sidecarResultsDir, new ObjectMapper()));
        } else {
            this.lifecycle = Optional.empty();
        }
    }

    public CuratorRunResult run() {
        return run(true, false, false);
    }

    public CuratorRunResult run(boolean dryRun) {
        return run(dryRun, false, false);
    }

    public CuratorRunResult run(boolean dryRun, boolean force) {
        return run(dryRun, force, false);
    }

    public CuratorRunResult run(boolean dryRun, boolean force, boolean discardOpenBatch) {
        if (dryRun) {
            return runUnlocked(true, force, discardOpenBatch);
        }
        try (CuratorStateStore.RunLock ignored = stateStore.acquireLock()) {
            return runUnlocked(false, force, discardOpenBatch);
        }
    }

    public FrameCleanupResult cleanup(boolean dryRun) {
        if (dryRun) {
            return cleanupUnlocked(true);
        }
        try (CuratorStateStore.RunLock ignored = stateStore.acquireLock()) {
            return cleanupUnlocked(false);
        }
    }

    private CuratorRunResult runUnlocked(boolean dryRun, boolean force, boolean discardOpenBatch) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, zone);
        String sinkId = frameSink.id();
        CuratorState state = stateStore.load();
        if (!dryRun) {
            state = reconcilePendingUploads(state);
            state = reconcileSidecarResults(state, sinkId, now);
        }
        Optional<String> manifestBatchId = lifecycle.flatMap(BatchLifecycleFiles::currentManifestBatchId);
        Optional<BatchResult> currentResult = manifestBatchId
                .flatMap(id -> lifecycle.flatMap(files -> files.findResult(id)))
                .filter(result -> !result.dryRun());
        boolean openBatch = manifestBatchId.isPresent()
                && !state.discardedBatchIds().contains(manifestBatchId.get())
                && CuratorStateTransitions.isOpenResult(currentResult);
        boolean discardedThisRun = false;
        if (openBatch && discardOpenBatch) {
            if (!dryRun) {
                String discardedBatchId = manifestBatchId.orElseThrow();
                state = CuratorStateTransitions.markBatchDiscarded(state, discardedBatchId);
                stateStore.save(state, false);
                if (lifecycle.isPresent()) {
                    lifecycle.get().markDiscarded(discardedBatchId, currentResult, now);
                }
                discardedThisRun = true;
            }
            openBatch = false;
        }
        if (openBatch) {
            return new CuratorRunResult(
                    List.of(),
                    new FrameSyncResult(sinkId, dryRun, false, List.of()),
                    dryRun,
                    false,
                    0,
                    0,
                    0,
                    0,
                    true,
                    manifestBatchId.orElse(null));
        }
        if (!dryRun
                && currentResult.isPresent()
                && currentResult.get().status() == BatchStatus.SUCCESS
                && lifecycle.isPresent()) {
            String currentBatchId = manifestBatchId.orElseThrow();
            Set<String> retained = lifecycle.get()
                    .retainedSuccessfulBatchIds(currentBatchId, stagingRetention);
            lifecycle.get().pruneBatchDirectories(retained);
        }
        if (!dryRun && !force && !discardedThisRun && today.equals(state.lastSuccessfulRunDate())) {
            return new CuratorRunResult(
                    List.of(),
                    new FrameSyncResult(sinkId, false, false, List.of()),
                    false,
                    true);
        }
        List<ImmichAsset> fetched = assetSource.fetchAssets();
        Selection selection = selectWithMetrics(fetched, state, now);
        List<ScoredAsset> selected = BatchBalancer.balance(
                selection.selected(), batchSize, zone, maxPerDay, maxPerYear);
        String batchId = nextBatchId(sinkId, now, state, manifestBatchId);
        if (selected.isEmpty()) {
            if (!dryRun) {
                state = CuratorStateTransitions.recordSuccessfulRun(state, today);
                stateStore.save(state, false);
            }
            return result(
                    List.of(),
                    new FrameSyncResult(sinkId, dryRun, false, List.of()),
                    dryRun,
                    false,
                    selection);
        }
        List<FrameAsset> assets = selected.stream()
                .map(scored -> {
                    ImmichAsset asset = scored.asset();
                    return new FrameAsset(
                            asset.id(),
                            asset.fileName(),
                            asset.takenAt(),
                            asset.width(),
                            asset.height(),
                            CaptureDates.resolve(asset, zone));
                })
                .toList();
        ManifestWindow window =
                new ManifestWindow(LocalDate.ofInstant(now, zone), windowDays, windowDays);
        if (dryRun) {
            FrameSyncResult syncResult = frameSink.sync(
                    new FrameBatch(batchId, assets, now, window),
                    true,
                    upload -> {
                        throw new IllegalStateException(
                                "Sink " + sinkId + " reported an upload during a dry run");
                    });
            return result(selected, syncResult, true, false, selection);
        }

        state = CuratorStateTransitions.addPendingUploads(state, selected, sinkId, batchId, now);
        stateStore.save(state, false);

        Set<String> selectedIds = selected.stream()
                .map(scored -> scored.asset().id())
                .collect(Collectors.toSet());
        Map<String, String> confirmedSinkAssetIds = new HashMap<>();
        StateRecorder recorder = new StateRecorder(stateStore, state);
        FrameSyncResult syncResult = frameSink.sync(
                new FrameBatch(batchId, assets, now, window),
                false,
                upload -> {
                    if (upload == null
                            || upload.immichAssetId() == null
                            || !selectedIds.contains(upload.immichAssetId())
                            || upload.sinkAssetId() == null
                            || upload.sinkAssetId().isBlank()) {
                        throw new IllegalStateException(
                                "Sink " + sinkId + " reported an invalid upload " + upload);
                    }
                    recorder.save(CuratorStateTransitions.recordUpload(
                            recorder.current(),
                            new UploadedAsset(
                                    upload.immichAssetId(),
                                    sinkId,
                                    upload.sinkAssetId(),
                                    batchId,
                                    now)));
                    confirmedSinkAssetIds.put(upload.immichAssetId(), upload.sinkAssetId());
                });
        Objects.requireNonNull(syncResult, "syncResult");
        if (syncResult.applied()) {
            if (frameSink.confirmsUploads()) {
                for (ScoredAsset scored : selected) {
                    String immichAssetId = scored.asset().id();
                    if (confirmedSinkAssetIds.containsKey(immichAssetId)) {
                        continue;
                    }
                    String sinkAssetId = syncResult.sinkAssetIds().get(immichAssetId);
                    if (sinkAssetId == null || sinkAssetId.isBlank()) {
                        throw new IllegalStateException("Sink " + sinkId
                                + " reported an applied sync without a sink asset id for " + immichAssetId);
                    }
                    confirmedSinkAssetIds.put(immichAssetId, sinkAssetId);
                    recorder.save(CuratorStateTransitions.recordUpload(
                            recorder.current(),
                            new UploadedAsset(immichAssetId, sinkId, sinkAssetId, batchId, now)));
                }
            } else {
                recorder.save(CuratorStateTransitions.retainPendingForStagedAssets(
                        recorder.current(),
                        sinkId,
                        selectedIds,
                        Set.copyOf(syncResult.assetIds())));
            }
            recorder.save(CuratorStateTransitions.recordSuccessfulRun(recorder.current(), today));
        }
        return result(selected, syncResult, false, false, selection);
    }

    public List<ScoredAsset> select(List<ImmichAsset> candidates, Instant now) {
        return selectWithMetrics(candidates, stateStore.load(), now).selected();
    }

    private Selection selectWithMetrics(List<ImmichAsset> candidates, CuratorState state, Instant now) {
        List<ScoredAsset> scored = scorer.score(candidates, now);
        List<ScoredAsset> deduplicated = deduplicator.deduplicate(scored);
        List<ScoredAsset> available = cooldownPolicy.filterAvailable(state, deduplicated, now);
        List<ScoredAsset> sorted = available.stream()
                .sorted(Comparator.comparingDouble(ScoredAsset::score)
                        .reversed()
                        .thenComparing((ScoredAsset scoredAsset) -> scoredAsset.asset().id()))
                .toList();
        return new Selection(
                sorted,
                candidates == null ? 0 : candidates.size(),
                scored.size(),
                deduplicated.size(),
                available.size());
    }

    private static CuratorRunResult result(
            List<ScoredAsset> selected,
            FrameSyncResult syncResult,
            boolean dryRun,
            boolean alreadyRanToday,
            Selection selection) {
        return new CuratorRunResult(
                selected,
                syncResult,
                dryRun,
                alreadyRanToday,
                selection.fetchedCandidates(),
                selection.seasonalMatches(),
                selection.deduplicatedCandidates(),
                selection.availableAfterCooldownCandidates());
    }

    private static final class StateRecorder {

        private final CuratorStateStore stateStore;
        private CuratorState current;

        private StateRecorder(CuratorStateStore stateStore, CuratorState initialState) {
            this.stateStore = stateStore;
            this.current = initialState;
        }

        private CuratorState current() {
            return current;
        }

        private void save(CuratorState updated) {
            stateStore.save(updated, false);
            this.current = updated;
        }
    }

    private record Selection(
            List<ScoredAsset> selected,
            int fetchedCandidates,
            int seasonalMatches,
            int deduplicatedCandidates,
            int availableAfterCooldownCandidates) {
    }

    private CuratorState reconcilePendingUploads(CuratorState state) {
        if (state.pendingUploads().isEmpty() || !frameSink.confirmsUploads()) {
            return state;
        }
        String sinkId = frameSink.id();
        List<PendingUpload> remaining = new ArrayList<>();
        List<UploadedAsset> recovered = new ArrayList<>();
        boolean changed = false;
        for (PendingUpload pending : state.pendingUploads()) {
            if (!sinkId.equals(pending.sinkId())) {
                remaining.add(pending);
                continue;
            }
            changed = true;
            Optional<String> sinkAssetId = frameSink.findSinkAssetId(pending.immichAssetId());
            if (sinkAssetId.isPresent() && !sinkAssetId.get().isBlank()) {
                recovered.add(new UploadedAsset(
                        pending.immichAssetId(),
                        sinkId,
                        sinkAssetId.get(),
                        pending.batchId(),
                        pending.startedAt()));
            }
        }
        if (!changed) {
            return state;
        }
        CuratorState current = CuratorStateTransitions.copyWith(
                state,
                state.lastShownAt(),
                state.uploadedAssets(),
                remaining,
                state.lastSuccessfulRunDate());
        for (UploadedAsset upload : recovered) {
            current = CuratorStateTransitions.recordUpload(current, upload);
        }
        stateStore.save(current, false);
        return current;
    }

    private FrameCleanupResult cleanupUnlocked(boolean dryRun) {
        CuratorState state = stateStore.load();
        String sinkId = frameSink.id();
        Set<String> trackedSinkAssetIds = state.uploadedAssets().stream()
                .filter(asset -> sinkId.equals(asset.sinkId()))
                .map(UploadedAsset::sinkAssetId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (trackedSinkAssetIds.isEmpty()) {
            return new FrameCleanupResult(sinkId, dryRun, !dryRun, List.of());
        }
        FrameCleanupResult result = frameSink.cleanup(Set.copyOf(trackedSinkAssetIds), dryRun);
        if (!dryRun && result.applied() && !result.removedAssetIds().isEmpty()) {
            Set<String> removed = Set.copyOf(result.removedAssetIds());
            List<UploadedAsset> remaining = state.uploadedAssets().stream()
                    .filter(asset -> !(sinkId.equals(asset.sinkId()) && removed.contains(asset.sinkAssetId())))
                    .toList();
            stateStore.save(
                    CuratorStateTransitions.copyWith(
                            state,
                            state.lastShownAt(),
                            remaining,
                            state.pendingUploads(),
                            state.lastSuccessfulRunDate()),
                    false);
        }
        return result;
    }

    private CuratorState reconcileSidecarResults(CuratorState state, String sinkId, Instant now) {
        if (lifecycle.isEmpty()) {
            return state;
        }
        CuratorState current = state;
        for (BatchResult result : lifecycle.get().readResults()) {
            String batchId = result.batchId();
            if (batchId == null || batchId.isBlank()) {
                continue;
            }
            boolean finalized = result.status() == BatchStatus.SUCCESS
                    || result.status() == BatchStatus.DISCARDED;
            if (finalized && current.reconciledBatchIds().contains(batchId)) {
                continue;
            }
            for (BatchResultItem item : result.items()) {
                if (item == null
                        || item.status() != ItemStatus.UPLOADED
                        || item.assetId() == null
                        || item.assetId().isBlank()
                        || item.sinkAssetId() == null
                        || item.sinkAssetId().isBlank()) {
                    continue;
                }
                Instant uploadedAt = item.finishedAt() != null
                        ? item.finishedAt()
                        : result.finishedAt() != null
                                ? result.finishedAt()
                                : CuratorStateTransitions.existingUploadedAt(current, sinkId, item.sinkAssetId())
                                        .orElse(now);
                current = CuratorStateTransitions.recordUpload(
                        current,
                        new UploadedAsset(
                                item.assetId(),
                                sinkId,
                                item.sinkAssetId(),
                                batchId,
                                uploadedAt));
            }
            if (finalized && !current.reconciledBatchIds().contains(batchId)) {
                current = CuratorStateTransitions.addReconciledBatchId(current, batchId);
            }
        }
        if (!current.equals(state)) {
            stateStore.save(current, false);
        }
        return current;
    }

    private String nextBatchId(
            String sinkId, Instant now, CuratorState state, Optional<String> manifestBatchId) {
        long epochMillis = now.toEpochMilli();
        String candidate = sinkId + "-" + epochMillis;
        while (isBatchIdUsed(candidate, state, manifestBatchId)) {
            epochMillis++;
            candidate = sinkId + "-" + epochMillis;
        }
        return candidate;
    }

    private boolean isBatchIdUsed(
            String candidate, CuratorState state, Optional<String> manifestBatchId) {
        if (manifestBatchId.filter(candidate::equals).isPresent()) {
            return true;
        }
        if (state.discardedBatchIds().contains(candidate)
                || state.reconciledBatchIds().contains(candidate)) {
            return true;
        }
        if (state.pendingUploads().stream().anyMatch(pending -> candidate.equals(pending.batchId()))) {
            return true;
        }
        if (state.uploadedAssets().stream().anyMatch(asset -> candidate.equals(asset.batchId()))) {
            return true;
        }
        return lifecycle
                .map(files -> files.findResult(candidate).isPresent())
                .orElse(false);
    }
}
