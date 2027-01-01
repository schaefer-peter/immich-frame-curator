package dev.schaefer.immich.curator.adapters.sink;

import dev.schaefer.immich.manifest.AtomicFiles;
import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.FrameAsset;
import dev.schaefer.immich.curator.domain.FrameBatch;
import dev.schaefer.immich.curator.ports.FrameCleanupResult;
import dev.schaefer.immich.curator.ports.FrameSink;
import dev.schaefer.immich.curator.ports.FrameSyncResult;
import dev.schaefer.immich.curator.ports.FrameUpload;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.manifest.ManifestWriter;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import org.jboss.logging.Logger;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class LocalStagingSink implements FrameSink {

    public static final String ID = "local-staging";

    private static final Logger LOG = Logger.getLogger(LocalStagingSink.class);
    private static final String BATCHES_DIRECTORY = "batches";
    private static final int MAX_SEGMENT_LENGTH = 100;

    private final Path stagingDirectory;
    private final ObjectMapper objectMapper;
    private final ImmichAssetSource assetSource;
    private final CleanupPolicy cleanupPolicy;

    @Inject
    public LocalStagingSink(
            CuratorConfig config,
            ObjectMapper objectMapper,
            ImmichAssetSource assetSource) {
        this(
                config.stagingDir(),
                objectMapper,
                assetSource,
                cleanupPolicy(config.cleanupPolicy()));
    }

    public LocalStagingSink(Path stagingDirectory, ObjectMapper objectMapper) {
        this(stagingDirectory, objectMapper, () -> List.of(), CleanupPolicy.DEFAULT);
    }

    public LocalStagingSink(
            Path stagingDirectory,
            ObjectMapper objectMapper,
            ImmichAssetSource assetSource) {
        this(stagingDirectory, objectMapper, assetSource, CleanupPolicy.DEFAULT);
    }

    public LocalStagingSink(
            Path stagingDirectory,
            ObjectMapper objectMapper,
            ImmichAssetSource assetSource,
            CleanupPolicy cleanupPolicy) {
        this.stagingDirectory = Objects.requireNonNull(stagingDirectory, "stagingDirectory")
                .toAbsolutePath()
                .normalize();
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.assetSource = Objects.requireNonNull(assetSource, "assetSource");
        this.cleanupPolicy = Objects.requireNonNull(cleanupPolicy, "cleanupPolicy");
    }

    public static CleanupPolicy cleanupPolicy(String configured) {
        if (configured == null || configured.isBlank()) {
            throw new IllegalArgumentException(
                    "curator.cleanup-policy (CURATOR_CLEANUP_POLICY) must be replace-tracked or none");
        }
        try {
            return CleanupPolicy.fromValue(configured.trim());
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException(
                    "curator.cleanup-policy (CURATOR_CLEANUP_POLICY) must be replace-tracked or none; got: "
                            + configured,
                    failure);
        }
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public boolean confirmsUploads() {
        return false;
    }

    @Override
    public FrameSyncResult sync(FrameBatch batch, boolean dryRun, Consumer<FrameUpload> onUploaded) {
        Objects.requireNonNull(batch, "batch");
        Objects.requireNonNull(onUploaded, "onUploaded");
        List<String> requestedAssetIds = batch.assetIds();
        if (dryRun) {
            return new FrameSyncResult(ID, true, false, requestedAssetIds);
        }

        String batchId = sanitizeSegment(batch.batchId(), "batch");
        Instant generatedAt = batch.createdAt() == null ? Instant.now() : batch.createdAt();
        List<ManifestItem> items = new ArrayList<>();
        List<String> stagedAssetIds = new ArrayList<>();
        Set<String> usedFileNames = new HashSet<>();
        int skipped = 0;

        for (FrameAsset asset : batch.assets()) {
            if (asset.width() == null
                    || asset.height() == null
                    || asset.width() <= 0
                    || asset.height() <= 0) {
                skipped++;
                LOG.warnf(
                        "Skipping Immich asset %s: unknown or invalid dimensions %sx%s",
                        asset.assetId(),
                        asset.width(),
                        asset.height());
                continue;
            }
            Optional<byte[]> downloaded;
            try {
                downloaded = assetSource.downloadOriginal(asset.assetId());
            } catch (RuntimeException failure) {
                LOG.warnf(
                        "Skipping Immich asset %s: download failed: %s",
                        asset.assetId(),
                        failure.getMessage());
                downloaded = Optional.empty();
            }
            if (downloaded == null || downloaded.isEmpty()) {
                skipped++;
                LOG.warnf("Skipping Immich asset %s: original unavailable", asset.assetId());
                continue;
            }

            String stagedFileName = uniqueFileName(
                    sanitizeSegment(asset.assetId(), "asset") + "." + extensionFor(asset.fileName()),
                    usedFileNames);
            String stagedFile = BATCHES_DIRECTORY + "/" + batchId + "/" + stagedFileName;
            Path target = stagingDirectory.resolve(stagedFile).normalize();
            if (!target.startsWith(stagingDirectory)) {
                throw new IllegalStateException("Staged path escapes staging directory: " + stagedFile);
            }
            try {
                AtomicFiles.writeBytes(target, downloaded.get());
                String sha256 = ManifestWriter.sha256Hex(target);
                items.add(new ManifestItem(
                        asset.assetId(),
                        asset.fileName(),
                        stagedFile,
                        sha256,
                        asset.takenAt(),
                        captureDateFor(asset),
                        asset.width(),
                        asset.height()));
                stagedAssetIds.add(asset.assetId());
            } catch (IOException failure) {
                throw new UncheckedIOException(
                        "Failed to stage Immich asset " + asset.assetId() + " in " + stagingDirectory,
                        failure);
            }
        }

        if (items.isEmpty()) {
            throw new IllegalStateException(
                    "No asset could be staged for batch " + batchId + "; skipped " + skipped
                            + " unavailable or invalid-dimension asset(s)");
        }

        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                batchId,
                generatedAt,
                Manifest.SINK_ID,
                false,
                windowFor(batch, generatedAt),
                cleanupPolicy,
                items);
        try {
            new ManifestWriter(objectMapper).write(stagingDirectory, manifest);
        } catch (IOException failure) {
            throw new UncheckedIOException(
                    "Failed to write staging manifest in " + stagingDirectory, failure);
        }
        LOG.infof(
                "Staged %d of %d asset(s) in batch %s; skipped %d unavailable or invalid-dimension asset(s)",
                items.size(),
                batch.assets().size(),
                batchId,
                skipped);
        return new FrameSyncResult(ID, false, true, stagedAssetIds);
    }

    @Override
    public Optional<String> findSinkAssetId(String immichAssetId) {
        // Staging only prepares the Aura handoff; the sidecar is the authority for uploaded asset IDs.
        return Optional.empty();
    }

    @Override
    public FrameCleanupResult cleanup(Set<String> trackedAssetIds, boolean dryRun) {
        // Batch retention and pruning are performed from confirmed sidecar results, not here.
        return new FrameCleanupResult(ID, dryRun, !dryRun, List.of());
    }

    private static ManifestWindow windowFor(FrameBatch batch, Instant generatedAt) {
        if (batch.window() != null) {
            return batch.window();
        }
        return new ManifestWindow(LocalDate.ofInstant(generatedAt, ZoneOffset.UTC), 0, 0);
    }

    private static LocalDate captureDateFor(FrameAsset asset) {
        if (asset.captureDate() != null) {
            return asset.captureDate();
        }
        if (asset.takenAt() == null) {
            return null;
        }
        return LocalDate.ofInstant(asset.takenAt(), ZoneOffset.UTC);
    }

    private static String extensionFor(String fileName) {
        if (fileName == null) {
            return "bin";
        }
        String trimmed = fileName.trim();
        int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
        String baseName = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
        int dot = baseName.lastIndexOf('.');
        if (dot <= 0 || dot == baseName.length() - 1) {
            return "bin";
        }
        String extension = baseName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!extension.matches("[a-z0-9]{1,10}")) {
            return "bin";
        }
        return extension;
    }

    private static String sanitizeSegment(String value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String sanitized = value.trim()
                .replaceAll("[^A-Za-z0-9_-]+", "_")
                .replaceAll("^_+|_+$", "");
        if (sanitized.isEmpty()) {
            return fallback;
        }
        if (sanitized.length() > MAX_SEGMENT_LENGTH) {
            sanitized = sanitized.substring(0, MAX_SEGMENT_LENGTH);
        }
        return sanitized;
    }

    private static String uniqueFileName(String baseName, Set<String> usedLowerCaseNames) {
        int dot = baseName.lastIndexOf('.');
        String stem = dot > 0 ? baseName.substring(0, dot) : baseName;
        String extension = dot > 0 ? baseName.substring(dot) : "";
        String candidate = baseName;
        int suffix = 2;
        while (!usedLowerCaseNames.add(candidate.toLowerCase(Locale.ROOT))) {
            candidate = stem + "-" + suffix + extension;
            suffix++;
        }
        return candidate;
    }
}
