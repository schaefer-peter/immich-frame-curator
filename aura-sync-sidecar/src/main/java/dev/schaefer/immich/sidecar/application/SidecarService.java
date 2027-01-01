package dev.schaefer.immich.sidecar.application;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchResultItem;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.domain.LocalIdentifiers;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.domain.TrackedAsset;
import dev.schaefer.immich.sidecar.ports.BatchResultStore;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.SidecarStateStore;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@ApplicationScoped
public class SidecarService {

    private final ManifestReader manifestReader;
    private final SidecarStateStore stateStore;
    private final BatchResultStore resultStore;
    private final Clock clock;
    private final ImagePreparer imagePreparer;
    private final SidecarConfig config;
    private final SidecarRunSettings explicitSettings;
    private final Sleeper sleeper;

    public SidecarService(
            ManifestReader manifestReader,
            SidecarStateStore stateStore,
            BatchResultStore resultStore,
            Clock clock) {
        this(
                manifestReader,
                stateStore,
                resultStore,
                clock,
                new ImagePreparer(),
                SidecarRunSettings.defaults(),
                null,
                Sleeper.system());
    }

    public SidecarService(
            ManifestReader manifestReader,
            SidecarStateStore stateStore,
            BatchResultStore resultStore,
            Clock clock,
            ImagePreparer imagePreparer) {
        this(
                manifestReader,
                stateStore,
                resultStore,
                clock,
                imagePreparer,
                SidecarRunSettings.defaults(),
                null,
                Sleeper.system());
    }

    public SidecarService(
            ManifestReader manifestReader,
            SidecarStateStore stateStore,
            BatchResultStore resultStore,
            Clock clock,
            SidecarRunSettings settings,
            Sleeper sleeper) {
        this(
                manifestReader,
                stateStore,
                resultStore,
                clock,
                new ImagePreparer(),
                settings,
                null,
                sleeper);
    }

    public SidecarService(
            ManifestReader manifestReader,
            SidecarStateStore stateStore,
            BatchResultStore resultStore,
            Clock clock,
            ImagePreparer imagePreparer,
            SidecarRunSettings settings,
            Sleeper sleeper) {
        this(
                manifestReader,
                stateStore,
                resultStore,
                clock,
                imagePreparer,
                settings,
                null,
                sleeper);
    }

    @Inject
    public SidecarService(
            ManifestReader manifestReader,
            SidecarStateStore stateStore,
            BatchResultStore resultStore,
            Clock clock,
            ImagePreparer imagePreparer,
            SidecarConfig config,
            Sleeper sleeper) {
        this(
                manifestReader,
                stateStore,
                resultStore,
                clock,
                imagePreparer,
                null,
                Objects.requireNonNull(config, "config"),
                sleeper);
    }

    private SidecarService(
            ManifestReader manifestReader,
            SidecarStateStore stateStore,
            BatchResultStore resultStore,
            Clock clock,
            ImagePreparer imagePreparer,
            SidecarRunSettings settings,
            SidecarConfig config,
            Sleeper sleeper) {
        this.manifestReader = Objects.requireNonNull(manifestReader, "manifestReader");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.resultStore = Objects.requireNonNull(resultStore, "resultStore");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.imagePreparer = Objects.requireNonNull(imagePreparer, "imagePreparer");
        this.explicitSettings = settings;
        this.config = config;
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        if (settings == null && config == null) {
            throw new IllegalArgumentException("SidecarService requires settings or config");
        }
    }

    public SidecarRunResult run(Path stagingDir, UploadPort uploadPort) {
        Objects.requireNonNull(stagingDir, "stagingDir");
        Objects.requireNonNull(uploadPort, "uploadPort");
        SidecarRunSettings settings = resolveSettings();
        Manifest manifest = manifestReader.readAndValidate(stagingDir);
        Optional<BatchResult> existing = resultStore.find(manifest.batchId());
        if (existing.isPresent() && existing.get().status() == BatchStatus.SUCCESS) {
            return new SidecarRunResult(existing.get(), true);
        }

        Map<String, BatchResultItem> existingItems = new LinkedHashMap<>();
        if (existing.isPresent()) {
            for (BatchResultItem existingItem : existing.get().items()) {
                if (existingItem != null && existingItem.assetId() != null) {
                    existingItems.put(existingItem.assetId(), existingItem);
                }
            }
        }
        Instant startedAt = existing
                .map(BatchResult::startedAt)
                .filter(Objects::nonNull)
                .orElseGet(clock::instant);
        List<BatchResultItem> items = new ArrayList<>();
        List<TrackedAsset> newlyTracked = new ArrayList<>();
        boolean stopped = false;
        boolean anyUploadAttempted = false;

        for (ManifestItem item : manifest.items()) {
            String localIdentifier = LocalIdentifiers.forAsset(manifest.sinkId(), item.assetId());
            BatchResultItem previous = existingItems.get(item.assetId());
            if (previous != null && previous.status() == ItemStatus.UPLOADED) {
                items.add(previous);
                if (previous.sinkAssetId() != null && !previous.sinkAssetId().isBlank()) {
                    String trackedLocalIdentifier =
                            previous.localIdentifier() == null || previous.localIdentifier().isBlank()
                                    ? localIdentifier
                                    : previous.localIdentifier();
                    Instant uploadedAt = previous.finishedAt() == null ? startedAt : previous.finishedAt();
                    newlyTracked.add(new TrackedAsset(
                            manifest.batchId(),
                            item.assetId(),
                            trackedLocalIdentifier,
                            previous.sinkAssetId(),
                            uploadedAt));
                }
                continue;
            }
            if (stopped) {
                items.add(new BatchResultItem(
                        item.assetId(),
                        localIdentifier,
                        null,
                        ItemStatus.SKIPPED,
                        0,
                        "not attempted after earlier item failure",
                        null,
                        null));
                continue;
            }
            Instant itemStarted = clock.instant();
            UploadOutcome outcome;
            int attempts = 0;
            PreparedImage preparedImage = null;
            RuntimeException preparationFailure = null;
            try {
                preparedImage = prepareStagedImage(stagingDir, item);
            } catch (RuntimeException failure) {
                preparationFailure = failure;
            }
            if (preparationFailure != null) {
                outcome = new UploadOutcome(
                        ItemStatus.FAILED,
                        null,
                        "Image preparation failed: " + errorMessage(preparationFailure),
                        0);
            } else {
                UploadRequest request =
                        new UploadRequest(manifest, item, localIdentifier, preparedImage);
                if (anyUploadAttempted && settings.delayBetweenAssetsMs() > 0) {
                    sleeper.sleep(settings.delayBetweenAssetsMs());
                }
                anyUploadAttempted = true;
                outcome = null;
                while (true) {
                    attempts++;
                    try {
                        outcome = uploadPort.upload(request);
                        if (outcome == null) {
                            throw new IllegalStateException("Upload adapter returned a null outcome");
                        }
                    } catch (RuntimeException failure) {
                        outcome = UploadOutcome.failed(errorMessage(failure));
                    }
                    if (outcome.status() != ItemStatus.FAILED
                            || !outcome.retryable()
                            || attempts >= settings.maxAttempts()) {
                        break;
                    }
                    long backoffMs = settings.backoffMillisForRetry(attempts);
                    if (backoffMs > 0) {
                        sleeper.sleep(backoffMs);
                    }
                }
            }
            Instant itemFinished = clock.instant();
            items.add(new BatchResultItem(
                    item.assetId(),
                    localIdentifier,
                    outcome.sinkAssetId(),
                    outcome.status(),
                    attempts,
                    outcome.error(),
                    itemStarted,
                    itemFinished));
            if ((outcome.status() == ItemStatus.UPLOADED || outcome.status() == ItemStatus.SKIPPED)
                    && outcome.sinkAssetId() != null
                    && !outcome.sinkAssetId().isBlank()) {
                newlyTracked.add(new TrackedAsset(
                        manifest.batchId(),
                        item.assetId(),
                        localIdentifier,
                        outcome.sinkAssetId(),
                        itemFinished));
            }
            if (outcome.status() == ItemStatus.FAILED) {
                stopped = true;
            }
        }

        long uploadedItems = items.stream()
                .filter(item -> item.status() == ItemStatus.UPLOADED)
                .count();
        double successRate = items.isEmpty() ? 1.0 : (double) uploadedItems / items.size();
        double acceptanceThreshold = settings.minSuccessRatio() == 0.0
                ? 1.0
                : settings.minSuccessRatio();
        boolean accepted = successRate >= acceptanceThreshold;
        BatchStatus batchStatus = accepted ? BatchStatus.SUCCESS : BatchStatus.PARTIAL;

        SidecarState currentState = stateStore.load();
        Set<String> currentBatchSinkAssetIds = new LinkedHashSet<>();
        for (BatchResultItem item : items) {
            if (item.sinkAssetId() != null && !item.sinkAssetId().isBlank()) {
                currentBatchSinkAssetIds.add(item.sinkAssetId());
            }
        }
        Set<String> removedSinkAssetIds = new LinkedHashSet<>();
        boolean cleanupFailed = false;
        boolean cleanupEligible = manifest.cleanupPolicy() == CleanupPolicy.REPLACE_TRACKED
                && accepted
                && settings.minSuccessRatio() > 0.0
                && successRate >= settings.minSuccessRatio();
        if (cleanupEligible) {
            Set<String> cleanupTargets = new LinkedHashSet<>();
            for (TrackedAsset tracked : currentState.trackedAssets()) {
                String sinkAssetId = tracked.sinkAssetId();
                if (sinkAssetId != null
                        && !sinkAssetId.isBlank()
                        && !currentBatchSinkAssetIds.contains(sinkAssetId)) {
                    cleanupTargets.add(sinkAssetId);
                }
            }
            if (!cleanupTargets.isEmpty()) {
                CleanupOutcome cleanupOutcome;
                try {
                    cleanupOutcome = uploadPort.cleanup(
                            new CleanupRequest(manifest.sinkId(), cleanupTargets));
                    if (cleanupOutcome == null) {
                        throw new IllegalStateException("Upload adapter returned a null cleanup outcome");
                    }
                } catch (RuntimeException failure) {
                    cleanupOutcome = CleanupOutcome.failure(
                            errorMessage(failure), Set.of(), cleanupTargets);
                }
                for (String removed : cleanupOutcome.removedSinkAssetIds()) {
                    if (cleanupTargets.contains(removed)) {
                        removedSinkAssetIds.add(removed);
                    }
                }
                if (!cleanupOutcome.success()) {
                    cleanupFailed = true;
                }
            }
        }
        if (cleanupFailed) {
            batchStatus = BatchStatus.PARTIAL;
        }

        Instant finishedAt = clock.instant();
        BatchResult result = new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                manifest.batchId(),
                batchStatus,
                startedAt,
                finishedAt,
                items);
        List<TrackedAsset> retainedTracked = currentState.trackedAssets().stream()
                .filter(tracked -> tracked.sinkAssetId() == null
                        || !removedSinkAssetIds.contains(tracked.sinkAssetId()))
                .toList();
        SidecarState updatedState = new SidecarState(
                SidecarState.CURRENT_SCHEMA_VERSION,
                manifest.batchId(),
                batchStatus,
                finishedAt,
                mergeTracked(retainedTracked, newlyTracked));
        stateStore.save(updatedState);
        resultStore.save(result);
        return new SidecarRunResult(result, false);
    }

    private SidecarRunSettings resolveSettings() {
        if (explicitSettings != null) {
            return explicitSettings;
        }
        return SidecarRunSettings.from(config);
    }

    private PreparedImage prepareStagedImage(Path stagingDir, ManifestItem item) {
        Path base = stagingDir.toAbsolutePath().normalize();
        Path stagedPath = base.resolve(item.stagedFile()).normalize();
        if (!stagedPath.startsWith(base)) {
            throw new IllegalArgumentException(
                    "Manifest item stagedFile resolves outside staging directory: " + item.stagedFile());
        }
        byte[] originalBytes;
        try {
            originalBytes = Files.readAllBytes(stagedPath);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to read staged file: " + stagedPath, failure);
        }
        return imagePreparer.prepare(originalBytes);
    }

    private static List<TrackedAsset> mergeTracked(
            List<TrackedAsset> existing, List<TrackedAsset> newlyTracked) {
        Map<String, TrackedAsset> merged = new LinkedHashMap<>();
        for (TrackedAsset asset : existing) {
            merged.put(trackedKey(asset), asset);
        }
        for (TrackedAsset asset : newlyTracked) {
            merged.entrySet().removeIf(entry -> sameSinkAssetId(entry.getValue(), asset));
            merged.put(trackedKey(asset), asset);
        }
        return List.copyOf(merged.values());
    }

    private static boolean sameSinkAssetId(TrackedAsset left, TrackedAsset right) {
        return left.sinkAssetId() != null
                && !left.sinkAssetId().isBlank()
                && left.sinkAssetId().equals(right.sinkAssetId());
    }

    private static String trackedKey(TrackedAsset asset) {
        if (asset.localIdentifier() != null && !asset.localIdentifier().isBlank()) {
            return asset.localIdentifier();
        }
        return asset.batchId() + ":" + asset.assetId();
    }

    private static String errorMessage(RuntimeException failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }
}
