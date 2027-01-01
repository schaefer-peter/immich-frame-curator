package dev.schaefer.immich.curator.adapters.state;

import dev.schaefer.immich.curator.adapters.fs.AtomicFiles;
import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.PendingUpload;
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
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@ApplicationScoped
public class JsonFileStateStore implements CuratorStateStore {

    static final int CURRENT_SCHEMA_VERSION = 4;

    private static final Set<String> V4_FIELDS = Set.of(
            "schemaVersion",
            "lastSuccessfulRunDate",
            "lastShownAt",
            "uploadedAssets",
            "pendingUploads",
            "discardedBatchIds",
            "reconciledBatchIds");
    private static final Set<String> V3_FIELDS = Set.of(
            "schemaVersion", "lastSuccessfulRunDate", "lastShownAt", "uploadedAssets", "pendingUploads");
    private static final Set<String> V2_FIELDS =
            Set.of("schemaVersion", "lastShownAt", "uploadedAssets", "pendingUploads");
    private static final Set<String> V1_FIELDS = Set.of("schemaVersion", "lastShownAt", "uploadedAssets");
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
        StateDocumentV4 document = new StateDocumentV4(
                CURRENT_SCHEMA_VERSION,
                state.lastSuccessfulRunDate(),
                state.lastShownAt(),
                state.uploadedAssets(),
                state.pendingUploads(),
                state.discardedBatchIds(),
                state.reconciledBatchIds());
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
        JsonNode versionNode = object.get("schemaVersion");
        int version;
        Set<String> expectedFields;
        if (versionNode == null) {
            version = 0;
            expectedFields = LEGACY_FIELDS;
        } else {
            if (!versionNode.isIntegralNumber()
                    || versionNode.asInt() < 1
                    || versionNode.asInt() > CURRENT_SCHEMA_VERSION) {
                throw invalid("unsupported schemaVersion; expected " + CURRENT_SCHEMA_VERSION);
            }
            version = versionNode.asInt();
            expectedFields = switch (version) {
                case 1 -> V1_FIELDS;
                case 2 -> V2_FIELDS;
                case 3 -> V3_FIELDS;
                default -> V4_FIELDS;
            };
        }
        Set<String> actualFields = new HashSet<>(object.propertyNames());
        if (!actualFields.equals(expectedFields)) {
            throw invalid("unexpected fields " + actualFields);
        }
        JsonNode lastShownNode = object.get("lastShownAt");
        if (lastShownNode == null || !lastShownNode.isObject()) {
            throw invalid("lastShownAt must be an object");
        }
        JsonNode uploadedNode = object.get("uploadedAssets");
        if (uploadedNode == null) {
            throw invalid("uploadedAssets is required");
        }
        if (version == CURRENT_SCHEMA_VERSION) {
            validateV2Collections(object, uploadedNode);
            validateRunDate(object);
            validateBatchIdArrays(object);
            StateDocumentV4 document;
            try {
                document = objectMapper.treeToValue(object, StateDocumentV4.class);
            } catch (RuntimeException failure) {
                throw invalid("failed to parse state fields: " + failure.getMessage(), failure);
            }
            validateLastShownAt(document.lastShownAt());
            validateUploadedAssets(document.uploadedAssets());
            validatePendingUploads(document.pendingUploads());
            validateBatchIds(document.discardedBatchIds(), "discardedBatchIds");
            validateBatchIds(document.reconciledBatchIds(), "reconciledBatchIds");
            return new CuratorState(
                    document.lastShownAt(),
                    document.uploadedAssets(),
                    document.pendingUploads(),
                    document.lastSuccessfulRunDate(),
                    document.discardedBatchIds(),
                    document.reconciledBatchIds());
        }
        if (version == 3) {
            validateV2Collections(object, uploadedNode);
            validateRunDate(object);
            StateDocumentV3 document;
            try {
                document = objectMapper.treeToValue(object, StateDocumentV3.class);
            } catch (RuntimeException failure) {
                throw invalid("failed to parse state fields: " + failure.getMessage(), failure);
            }
            validateLastShownAt(document.lastShownAt());
            validateUploadedAssets(document.uploadedAssets());
            validatePendingUploads(document.pendingUploads());
            return new CuratorState(
                    document.lastShownAt(),
                    document.uploadedAssets(),
                    document.pendingUploads(),
                    document.lastSuccessfulRunDate());
        }
        if (version == 2) {
            validateV2Collections(object, uploadedNode);
            StateDocumentV2 document;
            try {
                document = objectMapper.treeToValue(object, StateDocumentV2.class);
            } catch (RuntimeException failure) {
                throw invalid("failed to parse state fields: " + failure.getMessage(), failure);
            }
            validateLastShownAt(document.lastShownAt());
            validateUploadedAssets(document.uploadedAssets());
            validatePendingUploads(document.pendingUploads());
            return new CuratorState(
                    document.lastShownAt(),
                    document.uploadedAssets(),
                    document.pendingUploads(),
                    null);
        }
        if (!uploadedNode.isObject()) {
            throw invalid("uploadedAssets must be an object");
        }
        LegacyStateDocument document;
        try {
            document = objectMapper.treeToValue(object, LegacyStateDocument.class);
        } catch (RuntimeException failure) {
            throw invalid("failed to parse state fields: " + failure.getMessage(), failure);
        }
        validateLastShownAt(document.lastShownAt());
        validateLegacyUploadedAssets(document.uploadedAssets());
        // Older upload records have no sink attribution and may contain Immich ID fallbacks,
        // so they are dropped during migration to avoid claiming or deleting unknown items.
        return new CuratorState(document.lastShownAt(), List.of(), List.of(), null);
    }

    private void validateRunDate(ObjectNode object) {
        JsonNode runDateNode = object.get("lastSuccessfulRunDate");
        if (runDateNode == null || (!runDateNode.isNull() && !runDateNode.isString())) {
            throw invalid("lastSuccessfulRunDate must be a date string or null");
        }
    }

    private void validateBatchIdArrays(ObjectNode object) {
        for (String field : List.of("discardedBatchIds", "reconciledBatchIds")) {
            JsonNode node = object.get(field);
            if (node == null || !node.isArray()) {
                throw invalid(field + " must be an array");
            }
        }
    }

    private void validateBatchIds(List<String> batchIds, String field) {
        if (batchIds == null) {
            throw invalid(field + " must be an array");
        }
        Set<String> seen = new HashSet<>();
        for (String batchId : batchIds) {
            if (isBlank(batchId)) {
                throw invalid(field + " entries must be non-blank strings");
            }
            if (!seen.add(batchId)) {
                throw invalid("duplicate " + field + " entry: " + batchId);
            }
        }
    }

    private void validateV2Collections(ObjectNode object, JsonNode uploadedNode) {
        if (!uploadedNode.isArray()) {
            throw invalid("uploadedAssets must be an array");
        }
        JsonNode pendingNode = object.get("pendingUploads");
        if (pendingNode == null || !pendingNode.isArray()) {
            throw invalid("pendingUploads must be an array");
        }
    }

    private void validateLastShownAt(Map<String, Instant> lastShownAt) {
        if (lastShownAt == null) {
            throw invalid("lastShownAt must be an object");
        }
        lastShownAt.forEach((assetId, shownAt) -> {
            if (isBlank(assetId) || shownAt == null) {
                throw invalid("lastShownAt entries must have non-blank ids and timestamps");
            }
        });
    }

    private void validateUploadedAssets(List<UploadedAsset> uploadedAssets) {
        if (uploadedAssets == null) {
            throw invalid("uploadedAssets must be an array");
        }
        Set<String> seen = new HashSet<>();
        for (UploadedAsset asset : uploadedAssets) {
            if (asset == null
                    || isBlank(asset.immichAssetId())
                    || isBlank(asset.sinkId())
                    || isBlank(asset.sinkAssetId())
                    || isBlank(asset.batchId())
                    || asset.uploadedAt() == null) {
                throw invalid("uploadedAssets entries must have immichAssetId, sinkId, sinkAssetId, "
                        + "batchId, and uploadedAt");
            }
            if (!seen.add(asset.sinkId() + "\u0000" + asset.sinkAssetId())) {
                throw invalid("duplicate uploadedAssets entry for sink " + asset.sinkId());
            }
        }
    }

    private void validatePendingUploads(List<PendingUpload> pendingUploads) {
        if (pendingUploads == null) {
            throw invalid("pendingUploads must be an array");
        }
        Set<String> seen = new HashSet<>();
        for (PendingUpload pending : pendingUploads) {
            if (pending == null
                    || isBlank(pending.immichAssetId())
                    || isBlank(pending.sinkId())
                    || isBlank(pending.batchId())
                    || pending.startedAt() == null) {
                throw invalid("pendingUploads entries must have immichAssetId, sinkId, batchId, and startedAt");
            }
            if (!seen.add(pending.sinkId() + "\u0000" + pending.immichAssetId())) {
                throw invalid("duplicate pendingUploads entry for sink " + pending.sinkId());
            }
        }
    }

    private void validateLegacyUploadedAssets(Map<String, LegacyUploadedAsset> uploadedAssets) {
        if (uploadedAssets == null) {
            throw invalid("uploadedAssets must be an object");
        }
        uploadedAssets.forEach((assetId, entry) -> {
            if (isBlank(assetId)
                    || entry == null
                    || isBlank(entry.sinkAssetId())
                    || isBlank(entry.batchId())
                    || entry.uploadedAt() == null) {
                throw invalid("uploadedAssets entries must have sinkAssetId, batchId, and uploadedAt");
            }
        });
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

    record StateDocumentV4(
            int schemaVersion,
            LocalDate lastSuccessfulRunDate,
            Map<String, Instant> lastShownAt,
            List<UploadedAsset> uploadedAssets,
            List<PendingUpload> pendingUploads,
            List<String> discardedBatchIds,
            List<String> reconciledBatchIds) {
    }

    record StateDocumentV3(
            int schemaVersion,
            LocalDate lastSuccessfulRunDate,
            Map<String, Instant> lastShownAt,
            List<UploadedAsset> uploadedAssets,
            List<PendingUpload> pendingUploads) {
    }

    record StateDocumentV2(
            int schemaVersion,
            Map<String, Instant> lastShownAt,
            List<UploadedAsset> uploadedAssets,
            List<PendingUpload> pendingUploads) {
    }

    record LegacyStateDocument(
            Map<String, Instant> lastShownAt,
            Map<String, LegacyUploadedAsset> uploadedAssets) {
    }

    record LegacyUploadedAsset(String sinkAssetId, String batchId, Instant uploadedAt) {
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
