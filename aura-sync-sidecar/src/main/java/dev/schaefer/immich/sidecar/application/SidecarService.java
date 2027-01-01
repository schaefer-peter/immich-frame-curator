package dev.schaefer.immich.sidecar.application;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchResultItem;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.sidecar.domain.LocalIdentifiers;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.domain.TrackedAsset;
import dev.schaefer.immich.sidecar.ports.BatchResultStore;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

@ApplicationScoped
public class SidecarService {

    private final ManifestReader manifestReader;
    private final SidecarStateStore stateStore;
    private final BatchResultStore resultStore;
    private final Clock clock;

    @Inject
    public SidecarService(
            ManifestReader manifestReader,
            SidecarStateStore stateStore,
            BatchResultStore resultStore,
            Clock clock) {
        this.manifestReader = Objects.requireNonNull(manifestReader, "manifestReader");
        this.stateStore = Objects.requireNonNull(stateStore, "stateStore");
        this.resultStore = Objects.requireNonNull(resultStore, "resultStore");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public SidecarRunResult run(Path stagingDir, UploadPort uploadPort) {
        Objects.requireNonNull(stagingDir, "stagingDir");
        Objects.requireNonNull(uploadPort, "uploadPort");
        Manifest manifest = manifestReader.readAndValidate(stagingDir);
        Optional<BatchResult> existing = resultStore.find(manifest.batchId());
        if (existing.isPresent() && existing.get().status() == BatchStatus.SUCCESS) {
            return new SidecarRunResult(existing.get(), true);
        }

        Instant startedAt = clock.instant();
        List<BatchResultItem> items = new ArrayList<>();
        List<TrackedAsset> newlyTracked = new ArrayList<>();
        boolean anyFailed = false;
        boolean stopped = false;

        for (ManifestItem item : manifest.items()) {
            String localIdentifier = LocalIdentifiers.forAsset(manifest.sinkId(), item.assetId());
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
            PreparedImage image = readStagedImage(stagingDir, item);
            Instant itemStarted = clock.instant();
            UploadOutcome outcome;
            try {
                outcome = uploadPort.upload(new UploadRequest(manifest, item, localIdentifier, image));
                if (outcome == null) {
                    throw new IllegalStateException("Upload adapter returned a null outcome");
                }
            } catch (RuntimeException failure) {
                outcome = UploadOutcome.failed(errorMessage(failure));
            }
            Instant itemFinished = clock.instant();
            items.add(new BatchResultItem(
                    item.assetId(),
                    localIdentifier,
                    outcome.sinkAssetId(),
                    outcome.status(),
                    outcome.attempts(),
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
                anyFailed = true;
                stopped = true;
            }
        }

        BatchStatus batchStatus = anyFailed ? BatchStatus.PARTIAL : BatchStatus.SUCCESS;
        Instant finishedAt = clock.instant();
        BatchResult result = new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                manifest.batchId(),
                batchStatus,
                startedAt,
                finishedAt,
                items);
        resultStore.save(result);

        SidecarState currentState = stateStore.load();
        SidecarState updatedState = new SidecarState(
                SidecarState.CURRENT_SCHEMA_VERSION,
                manifest.batchId(),
                batchStatus,
                finishedAt,
                mergeTracked(currentState.trackedAssets(), newlyTracked));
        stateStore.save(updatedState);
        return new SidecarRunResult(result, false);
    }

    private PreparedImage readStagedImage(Path stagingDir, ManifestItem item) {
        Path base = stagingDir.toAbsolutePath().normalize();
        Path stagedPath = base.resolve(item.stagedFile()).normalize();
        if (!stagedPath.startsWith(base)) {
            throw new IllegalArgumentException(
                    "Manifest item stagedFile resolves outside staging directory: " + item.stagedFile());
        }
        try {
            byte[] bytes = Files.readAllBytes(stagedPath);
            int width = item.width() == null ? 0 : item.width();
            int height = item.height() == null ? 0 : item.height();
            return new PreparedImage(bytes, "image/jpeg", width, height);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to read staged file: " + stagedPath, failure);
        }
    }

    private static List<TrackedAsset> mergeTracked(
            List<TrackedAsset> existing, List<TrackedAsset> newlyTracked) {
        Map<String, TrackedAsset> merged = new LinkedHashMap<>();
        for (TrackedAsset asset : existing) {
            merged.put(trackedKey(asset), asset);
        }
        for (TrackedAsset asset : newlyTracked) {
            merged.put(trackedKey(asset), asset);
        }
        return List.copyOf(merged.values());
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
