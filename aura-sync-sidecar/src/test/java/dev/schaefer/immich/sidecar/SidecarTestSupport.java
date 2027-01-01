package dev.schaefer.immich.sidecar;

import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.manifest.ManifestWriter;
import dev.schaefer.immich.sidecar.adapters.state.FileBatchResultStore;
import dev.schaefer.immich.sidecar.adapters.state.JsonSidecarStateStore;
import dev.schaefer.immich.sidecar.application.ImagePreparer;
import dev.schaefer.immich.sidecar.application.SidecarRunSettings;
import dev.schaefer.immich.sidecar.application.SidecarService;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.domain.TrackedAsset;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import tools.jackson.databind.ObjectMapper;

final class SidecarTestSupport {

    static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    static final Instant GENERATED_AT = Instant.parse("2026-12-22T11:00:00Z");
    static final Instant CAPTURED_AT = Instant.parse("2025-12-22T10:00:00Z");
    static final LocalDate CAPTURE_DATE = LocalDate.of(2025, 12, 22);
    static final LocalDate REFERENCE_DATE = LocalDate.of(2026, 12, 22);

    static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private SidecarTestSupport() {
    }

    static Manifest writeManifest(Path stagingDir, String batchId, List<String> assetIds) throws IOException {
        return writeManifest(stagingDir, batchId, assetIds, CleanupPolicy.REPLACE_TRACKED);
    }

    static Manifest writeManifest(
            Path stagingDir,
            String batchId,
            List<String> assetIds,
            CleanupPolicy cleanupPolicy) throws IOException {
        ManifestWriter writer = new ManifestWriter(OBJECT_MAPPER);
        byte[] imageBytes = TestImages.png(40, 30);
        List<ManifestItem> items = assetIds.stream()
                .map(assetId -> {
                    String stagedFile = "batches/" + batchId + "/" + assetId + ".jpg";
                    Path stagedPath = stagingDir.resolve(stagedFile);
                    try {
                        Files.createDirectories(stagedPath.getParent());
                        Files.write(stagedPath, imageBytes);
                        String sha256 = ManifestWriter.sha256Hex(stagedPath);
                        return new ManifestItem(
                                assetId,
                                assetId + ".jpg",
                                stagedFile,
                                sha256,
                                CAPTURED_AT,
                                CAPTURE_DATE,
                                40,
                                30);
                    } catch (IOException failure) {
                        throw new IllegalStateException(failure);
                    }
                })
                .toList();
        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                batchId,
                GENERATED_AT,
                Manifest.SINK_ID,
                false,
                new ManifestWindow(REFERENCE_DATE, 14, 14),
                cleanupPolicy,
                items);
        writer.write(stagingDir, manifest);
        return manifest;
    }

    static SidecarState seedTracked(Path stateDir, List<TrackedAsset> trackedAssets) {
        JsonSidecarStateStore store = new JsonSidecarStateStore(stateDir);
        SidecarState state = new SidecarState(
                SidecarState.CURRENT_SCHEMA_VERSION,
                "batch-previous",
                dev.schaefer.immich.manifest.BatchStatus.SUCCESS,
                GENERATED_AT,
                trackedAssets);
        store.save(state);
        return state;
    }

    static SidecarService service(
            Path stateDir,
            SidecarRunSettings settings,
            List<Long> sleeps) {
        return new SidecarService(
                new ManifestReader(OBJECT_MAPPER),
                new JsonSidecarStateStore(stateDir),
                new FileBatchResultStore(stateDir),
                Clock.fixed(NOW, ZoneOffset.UTC),
                new ImagePreparer(),
                settings,
                sleeps::add);
    }
}
