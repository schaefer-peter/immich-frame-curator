package dev.schaefer.immich.curator.adapters.state;

import dev.schaefer.immich.curator.adapters.fs.AtomicFiles;
import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.UploadedAsset;
import dev.schaefer.immich.curator.ports.CuratorStateStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@ApplicationScoped
public class JsonFileStateStore implements CuratorStateStore {

    static final int CURRENT_SCHEMA_VERSION = 1;

    private static final Set<String> VERSIONED_FIELDS =
            Set.of("schemaVersion", "lastShownAt", "uploadedAssets");
    private static final Set<String> LEGACY_FIELDS = Set.of("lastShownAt", "uploadedAssets");

    private final Path stateFile;
    private final ObjectMapper objectMapper;

    @Inject
    public JsonFileStateStore(CuratorConfig config, ObjectMapper objectMapper) {
        this(config.stateFile(), objectMapper);
    }

    public JsonFileStateStore(Path stateFile, ObjectMapper objectMapper) {
        this.stateFile = Objects.requireNonNull(stateFile, "stateFile").toAbsolutePath().normalize();
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @Override
    public CuratorState load() {
        if (!Files.isRegularFile(stateFile)) {
            return CuratorState.empty();
        }
        try {
            JsonNode root = objectMapper.readTree(stateFile.toFile());
            return parseDocument(root);
        } catch (IllegalStateException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw invalid("failed to parse JSON", failure);
        }
    }

    @Override
    public void save(CuratorState state, boolean dryRun) {
        Objects.requireNonNull(state, "state");
        if (dryRun) {
            return;
        }
        StateDocument document = new StateDocument(
                CURRENT_SCHEMA_VERSION, state.lastShownAt(), state.uploadedAssets());
        try {
            AtomicFiles.writeJson(stateFile, document, objectMapper);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to write curator state to " + stateFile, failure);
        }
    }

    @Override
    public RunLock acquireLock() {
        Path parent = stateFile.getParent();
        Path lockFile = stateFile.resolveSibling(stateFile.getFileName() + ".lock");
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            FileChannel channel = FileChannel.open(
                    lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException unavailable) {
                lock = null;
            }
            if (lock == null) {
                channel.close();
                throw new IllegalStateException(
                        "Another curator run is already in progress for " + stateFile);
            }
            return new FileRunLock(channel, lock);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to lock curator state " + stateFile, failure);
        }
    }

    private CuratorState parseDocument(JsonNode root) {
        if (root == null || !root.isObject()) {
            throw invalid("expected a JSON object");
        }
        ObjectNode object = (ObjectNode) root;
        boolean legacy = !object.has("schemaVersion");
        Set<String> expectedFields = legacy ? LEGACY_FIELDS : VERSIONED_FIELDS;
        Set<String> actualFields = new HashSet<>(object.propertyNames());
        if (!actualFields.equals(expectedFields)) {
            throw invalid("unexpected fields " + actualFields);
        }
        if (!legacy) {
            requireVersion(object.get("schemaVersion"));
        }
        JsonNode lastShownNode = object.get("lastShownAt");
        JsonNode uploadedNode = object.get("uploadedAssets");
        if (lastShownNode == null || !lastShownNode.isObject()) {
            throw invalid("lastShownAt must be an object");
        }
        if (uploadedNode == null || !uploadedNode.isObject()) {
            throw invalid("uploadedAssets must be an object");
        }
        Map<String, Instant> lastShownAt;
        Map<String, UploadedAsset> uploaded;
        try {
            if (legacy) {
                LegacyStateDocument document = objectMapper.treeToValue(object, LegacyStateDocument.class);
                lastShownAt = document.lastShownAt();
                uploaded = document.uploadedAssets();
            } else {
                StateDocument document = objectMapper.treeToValue(object, StateDocument.class);
                lastShownAt = document.lastShownAt();
                uploaded = document.uploadedAssets();
            }
        } catch (RuntimeException failure) {
            throw invalid("failed to parse state fields: " + failure.getMessage(), failure);
        }
        if (lastShownAt == null) {
            throw invalid("lastShownAt must be an object");
        }
        lastShownAt.forEach((assetId, shownAt) -> {
            if (isBlank(assetId) || shownAt == null) {
                throw invalid("lastShownAt entries must have non-blank ids and timestamps");
            }
        });
        if (uploaded == null) {
            throw invalid("uploadedAssets must be an object");
        }
        uploaded.forEach((assetId, entry) -> validateUploaded(assetId, entry));
        return new CuratorState(lastShownAt, uploaded);
    }

    private void requireVersion(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || node.asInt() != CURRENT_SCHEMA_VERSION) {
            throw invalid("unsupported schemaVersion; expected " + CURRENT_SCHEMA_VERSION);
        }
    }

    private void validateUploaded(String assetId, UploadedAsset entry) {
        if (isBlank(assetId)
                || entry == null
                || isBlank(entry.sinkAssetId())
                || isBlank(entry.batchId())
                || entry.uploadedAt() == null) {
            throw invalid("uploadedAssets entries must have sinkAssetId, batchId, and uploadedAt");
        }
    }

    private IllegalStateException invalid(String reason) {
        return new IllegalStateException("Invalid curator state in " + stateFile + ": " + reason);
    }

    private IllegalStateException invalid(String reason, Throwable cause) {
        return new IllegalStateException("Invalid curator state in " + stateFile + ": " + reason, cause);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    record StateDocument(
            int schemaVersion,
            Map<String, Instant> lastShownAt,
            Map<String, UploadedAsset> uploadedAssets) {
    }

    record LegacyStateDocument(
            Map<String, Instant> lastShownAt,
            Map<String, UploadedAsset> uploadedAssets) {
    }

    private static final class FileRunLock implements RunLock {

        private final FileChannel channel;
        private final FileLock lock;

        private FileRunLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() {
            try {
                try {
                    lock.release();
                } finally {
                    channel.close();
                }
            } catch (IOException failure) {
                throw new UncheckedIOException("Failed to release curator state lock", failure);
            }
        }
    }
}
