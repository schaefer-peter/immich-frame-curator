package dev.schaefer.immich.curator.adapters.sink;

import tools.jackson.databind.ObjectMapper;
import dev.schaefer.immich.curator.adapters.fs.AtomicFiles;
import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.FrameAsset;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.FrameUpload;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

@ApplicationScoped
public class LocalStagingSink implements FrameSink {

    public static final String ID = "local-staging";

    private static final String MANIFEST_FILE = "manifest.json";

    private final Path stagingDirectory;
    private final ObjectMapper objectMapper;

    @Inject
    public LocalStagingSink(CuratorConfig config, ObjectMapper objectMapper) {
        this(config.staging().directory(), objectMapper);
    }

    public LocalStagingSink(Path stagingDirectory, ObjectMapper objectMapper) {
        this.stagingDirectory = Objects.requireNonNull(stagingDirectory, "stagingDirectory")
                .toAbsolutePath()
                .normalize();
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public FrameSyncResult sync(FrameBatch batch, boolean dryRun, Consumer<FrameUpload> onUploaded) {
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(onUploaded, "onUploaded");
        List<String> assetIds = batch.assetIds();
        if (dryRun) {
            return new FrameSyncResult(ID, true, false, assetIds);
        }

        try {
            Files.createDirectories(stagingDirectory);
            Map<String, FrameAsset> assetsById = new LinkedHashMap<>();
            StagingManifest existing = readManifestIfPresent();
            if (existing != null) {
                existing.assets().forEach(asset -> assetsById.put(asset.assetId(), asset));
            }
            batch.assets().forEach(asset -> assetsById.put(asset.assetId(), asset));

            StagingManifest manifest = new StagingManifest(
                    StagingManifest.CURRENT_SCHEMA_VERSION, ID, batch.createdAt(), List.copyOf(assetsById.values()));
            writeManifest(manifest);
            Map<String, String> sinkAssetIds = new LinkedHashMap<>();
            for (FrameAsset asset : batch.assets()) {
                String sinkAssetId = asset.assetId();
                sinkAssetIds.put(asset.assetId(), sinkAssetId);
                onUploaded.accept(new FrameUpload(asset.assetId(), sinkAssetId));
            }
            return new FrameSyncResult(ID, false, true, assetIds, Map.copyOf(sinkAssetIds));
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to write staging manifest in " + stagingDirectory, failure);
        }
    }

    @Override
    public Optional<String> findSinkAssetId(String immichAssetId) {
        if (immichAssetId == null || immichAssetId.isBlank()) {
            return Optional.empty();
        }
        try {
            StagingManifest manifest = readManifestIfPresent();
            if (manifest == null) {
                return Optional.empty();
            }
            return manifest.assets().stream()
                    .map(FrameAsset::assetId)
                    .filter(immichAssetId::equals)
                    .findFirst();
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to read staging manifest in " + stagingDirectory, failure);
        }
    }

    @Override
    public FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun) {
        Set<String> tracked = trackedAssetIds == null ? Set.of() : Set.copyOf(trackedAssetIds);
        try {
            StagingManifest manifest = readManifestIfPresent();
            if (manifest == null) {
                return new FrameCleanupResult(ID, dryRun, !dryRun, List.of());
            }

            List<String> removed = manifest.assets().stream()
                    .map(FrameAsset::assetId)
                    .filter(tracked::contains)
                    .sorted()
                    .toList();
            if (dryRun) {
                return new FrameCleanupResult(ID, true, false, removed);
            }
            if (!removed.isEmpty()) {
                List<FrameAsset> kept = manifest.assets().stream()
                        .filter(asset -> !tracked.contains(asset.assetId()))
                        .toList();
                writeManifest(new StagingManifest(
                        manifest.schemaVersion(), ID, Instant.now(), kept));
            }
            return new FrameCleanupResult(ID, false, true, removed);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to clean up staging manifest in " + stagingDirectory, failure);
        }
    }

    private StagingManifest readManifestIfPresent() throws IOException {
        Path manifestFile = stagingDirectory.resolve(MANIFEST_FILE);
        if (!Files.isRegularFile(manifestFile)) {
            return null;
        }
        return objectMapper.readValue(manifestFile.toFile(), StagingManifest.class);
    }

    private void writeManifest(StagingManifest manifest) throws IOException {
        AtomicFiles.writeJson(stagingDirectory.resolve(MANIFEST_FILE), manifest, objectMapper);
    }
}
