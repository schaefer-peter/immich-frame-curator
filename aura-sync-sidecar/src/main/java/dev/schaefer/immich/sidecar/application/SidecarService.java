package dev.schaefer.immich.sidecar.application;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchResultItem;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.CleanupStatus;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.manifest.StagedFiles;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.domain.ErrorMessages;
import dev.schaefer.immich.sidecar.domain.LocalIdentifiers;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.domain.TrackedAsset;
import dev.schaefer.immich.sidecar.ports.BatchResultStore;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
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
import org.jboss.logging.Logger;

@ApplicationScoped
public class SidecarService {

    private static final Logger LOG = Logger.getLogger(SidecarService.class);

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
        if (manifest.items().isEmpty()) {
            throw new IllegalArgumentException("Manifest items must not be empty");
        }
        Optional<BatchResult> existing = resultStore.find(manifest.batchId());
        if (existing.isPresent() && shouldSkipExisting(existing.get())) {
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
                    newlyTracked.add(trackedAsset(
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
                        "Image preparation failed: " + ErrorMessages.message(preparationFailure),
                        0);
            } else {
                UploadRequest request =
                        new UploadRequest(manifest, item, localIdentifier, preparedImage);
                if (anyUploadAttempted && settings.delayBetweenAssetsMs() > 0) {
                    sleeper.sleep(settings.delayBetweenAssetsMs());
                }
                anyUploadAttempted = true;
                outcome = null;
                String knownSinkAssetId = null;
                while (true) {
                    attempts++;
                    try {
                        outcome = uploadPort.upload(request);
                        if (outcome == null) {
                            throw new IllegalStateException("Upload adapter returned a null outcome");
                        }
                    } catch (RuntimeException failure) {
                        outcome = UploadOutcome.failed(ErrorMessages.message(failure));
                    }
                    if (outcome.sinkAssetId() != null && !outcome.sinkAssetId().isBlank()) {
                        knownSinkAssetId = outcome.sinkAssetId();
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
                if (outcome.status() == ItemStatus.FAILED
                        && (outcome.sinkAssetId() == null || outcome.sinkAssetId().isBlank())
                        && knownSinkAssetId != null) {
                    outcome = UploadOutcome.failedWithSinkAssetId(
                            knownSinkAssetId,
                            outcome.error(),
                            outcome.attempts(),
                            outcome.retryable());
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
            if (outcome.sinkAssetId() != null && !outcome.sinkAssetId().isBlank()) {
                // Track known sink assets even when the item failed after batch_update created
                // the asset, so failed/discarded batches can still be cleaned up later.
                newlyTracked.add(trackedAsset(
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
        CleanupStatus cleanupStatus = CleanupStatus.SKIPPED;
        String cleanupError = null;
        boolean cleanupEligible = manifest.cleanupPolicy() == CleanupPolicy.REPLACE_TRACKED
                && accepted
                && settings.minSuccessRatio() > 0.0;
        if (cleanupEligible) {
            Map<String, CleanupAsset> cleanupTargetsById = new LinkedHashMap<>();
            for (TrackedAsset tracked : currentState.trackedAssets()) {
                String sinkAssetId = tracked.sinkAssetId();
                if (sinkAssetId != null
                        && !sinkAssetId.isBlank()
                        && !currentBatchSinkAssetIds.contains(sinkAssetId)) {
                    cleanupTargetsById.putIfAbsent(
                            sinkAssetId,
                            new CleanupAsset(sinkAssetId, tracked.localIdentifier()));
                }
            }
            List<CleanupAsset> cleanupTargets = List.copyOf(cleanupTargetsById.values());
            Set<String> cleanupTargetIds = cleanupTargetsById.keySet();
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
                            ErrorMessages.message(failure), Set.of(), cleanupTargetIds);
                }
                for (String removed : cleanupOutcome.removedSinkAssetIds()) {
                    if (cleanupTargetIds.contains(removed)) {
                        removedSinkAssetIds.add(removed);
                    }
                }
                if (cleanupOutcome.success()) {
                    cleanupStatus = CleanupStatus.SUCCEEDED;
                } else {
                    cleanupStatus = CleanupStatus.FAILED;
                    cleanupError = cleanupErrorMessage(cleanupOutcome);
                    LOG.warnf(
                            "Cleanup failed for batch %s: %s; retaining unremoved tracked assets for retry",
                            manifest.batchId(),
                            cleanupError);
                }
            }
        }

        Instant finishedAt = clock.instant();
        BatchResult result = new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                manifest.batchId(),
                batchStatus,
                startedAt,
                finishedAt,
                items,
                cleanupStatus,
                cleanupError);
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

    private static boolean shouldSkipExisting(BatchResult existing) {
        if (existing.status() == BatchStatus.DISCARDED) {
            return true;
        }
        if (existing.status() == BatchStatus.SUCCESS) {
            return existing.cleanupStatus() != CleanupStatus.FAILED;
        }
        return false;
    }

    private static String cleanupErrorMessage(CleanupOutcome outcome) {
        String error = outcome.error();
        if (error == null || error.isBlank()) {
            error = "Cleanup failed";
        }
        List<String> failedIds = outcome.failedSinkAssetIds().stream()
                .filter(id -> id != null && !id.isBlank())
                .sorted()
                .toList();
        if (!failedIds.isEmpty()) {
            return error + " (failed sink asset IDs: " + String.join(", ", failedIds) + ")";
        }
        return error;
    }

    private SidecarRunSettings resolveSettings() {
        if (explicitSettings != null) {
            return explicitSettings;
        }
        return SidecarRunSettings.from(config);
    }

    private PreparedImage prepareStagedImage(Path stagingDir, ManifestItem item) {
        Path stagedPath = StagedFiles.resolveExistingFile(stagingDir, item.stagedFile());
        byte[] originalBytes;
        try {
            originalBytes = Files.readAllBytes(stagedPath);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to read staged file: " + stagedPath, failure);
        }
        return imagePreparer.prepare(originalBytes);
    }

    private static TrackedAsset trackedAsset(
            String batchId,
            String assetId,
            String localIdentifier,
            String sinkAssetId,
            Instant uploadedAt) {
        return new TrackedAsset(batchId, assetId, localIdentifier, sinkAssetId, uploadedAt);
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
}
