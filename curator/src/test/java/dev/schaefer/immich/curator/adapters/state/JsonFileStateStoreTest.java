package dev.schaefer.immich.curator.adapters.state;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.PendingUpload;
import dev.schaefer.immich.curator.domain.UploadedAsset;
import dev.schaefer.immich.curator.ports.CuratorStateStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class JsonFileStateStoreTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void roundTripsStateCreatesParentDirectoriesAndSkipsDryRun() {
        Path stateFile = tempDir.resolve("nested/data/state.json");
        JsonFileStateStore store = new JsonFileStateStore(stateFile, objectMapper);

        assertEquals(CuratorState.empty(), store.load());

        Instant shownAt = Instant.parse("2026-12-01T10:00:00Z");
        Instant uploadedAt = Instant.parse("2026-12-01T10:05:00Z");
        CuratorState state = new CuratorState(
                Map.of("asset-a", shownAt),
                List.of(new UploadedAsset("asset-a", "local-staging", "sink-asset-1", "batch-1", uploadedAt)),
                List.of(new PendingUpload("asset-b", "local-staging", "batch-2", uploadedAt)),
                LocalDate.of(2026, 12, 22));

        store.save(state, true);
        assertFalse(Files.exists(stateFile));
        assertFalse(Files.exists(stateFile.getParent()));

        store.save(state, false);
        assertTrue(Files.isRegularFile(stateFile));

        JsonFileStateStore reloaded = new JsonFileStateStore(stateFile, objectMapper);
        assertEquals(state, reloaded.load());

        reloaded.save(CuratorState.empty(), true);
        assertEquals(state, reloaded.load());
    }

    @Test
    void rejectsValidJsonThatIsNotCuratorState() throws IOException {
        Path stateFile = tempDir.resolve("state.json");
        JsonFileStateStore store = new JsonFileStateStore(stateFile, objectMapper);
        String[] invalidDocuments = {
                "",
                "null",
                "[]",
                "{}",
                "{\"foo\":1}",
                "{\"schemaVersion\":2,\"sinkId\":\"local-staging\","
                        + "\"updatedAt\":\"2026-12-01T00:00:00Z\",\"assets\":[]}",
                "{\"schemaVersion\":3,\"lastShownAt\":{},\"uploadedAssets\":[],\"pendingUploads\":[]}",
                "{\"schemaVersion\":3,\"lastSuccessfulRunDate\":\"not-a-date\",\"lastShownAt\":{},"
                        + "\"uploadedAssets\":[],\"pendingUploads\":[]}",
                "{\"schemaVersion\":2,\"lastShownAt\":{},\"uploadedAssets\":[]}",
                "{\"schemaVersion\":1,\"lastShownAt\":{},\"uploadedAssets\":{},\"extra\":true}",
                "{\"schemaVersion\":2,\"lastShownAt\":[],\"uploadedAssets\":[],\"pendingUploads\":[]}",
                "{\"lastShownAt\":{}}",
                "{\"schemaVersion\":2,\"lastShownAt\":{\"a\":null},\"uploadedAssets\":[],\"pendingUploads\":[]}",
                "{\"schemaVersion\":2,\"lastShownAt\":{},\"uploadedAssets\":{},\"pendingUploads\":[]}",
                "{\"schemaVersion\":2,\"lastShownAt\":{},\"uploadedAssets\":[{}],\"pendingUploads\":[]}",
                "{\"schemaVersion\":2,\"lastShownAt\":{},\"uploadedAssets\":[],\"pendingUploads\":[{}]}",
                "{\"schemaVersion\":2,\"lastShownAt\":{},\"uploadedAssets\":["
                        + "{\"immichAssetId\":\"a\",\"sinkId\":\"s\",\"sinkAssetId\":\"x\",\"batchId\":\"b\","
                        + "\"uploadedAt\":\"2026-12-01T10:05:00Z\"},"
                        + "{\"immichAssetId\":\"b\",\"sinkId\":\"s\",\"sinkAssetId\":\"x\",\"batchId\":\"b\","
                        + "\"uploadedAt\":\"2026-12-01T10:05:00Z\"}],\"pendingUploads\":[]}",
                "{\"lastShownAt\":"
        };

        for (String invalidDocument : invalidDocuments) {
            Files.writeString(stateFile, invalidDocument);
            assertThrows(IllegalStateException.class, store::load, invalidDocument);
            assertEquals(invalidDocument, Files.readString(stateFile));
        }
    }

    @Test
    void migratesLegacyAndV1StateKeepingCooldownAndDroppingUnsafeUploads() throws IOException {
        Path stateFile = tempDir.resolve("state.json");
        String[] oldDocuments = {
                "{\"lastShownAt\":{\"asset-a\":\"2026-12-01T10:00:00Z\"},"
                        + "\"uploadedAssets\":{\"asset-a\":{\"sinkAssetId\":\"sink-asset-1\","
                        + "\"batchId\":\"batch-1\",\"uploadedAt\":\"2026-12-01T10:05:00Z\"}}}",
                "{\"schemaVersion\":1,\"lastShownAt\":{\"asset-a\":\"2026-12-01T10:00:00Z\"},"
                        + "\"uploadedAssets\":{\"asset-a\":{\"sinkAssetId\":\"sink-asset-1\","
                        + "\"batchId\":\"batch-1\",\"uploadedAt\":\"2026-12-01T10:05:00Z\"}}}"
        };
        JsonFileStateStore store = new JsonFileStateStore(stateFile, objectMapper);

        for (String oldDocument : oldDocuments) {
            Files.writeString(stateFile, oldDocument);

            CuratorState state = store.load();

            assertEquals(Instant.parse("2026-12-01T10:00:00Z"), state.lastShownAt().get("asset-a"));
            assertTrue(state.uploadedAssets().isEmpty());
            assertTrue(state.pendingUploads().isEmpty());

            store.save(state, false);
            String saved = Files.readString(stateFile);
            assertTrue(saved.contains("\"schemaVersion\""));
            assertTrue(saved.contains("\"pendingUploads\""));
            assertEquals(state, store.load());
        }
    }

    @Test
    void migratesV2StateKeepingUploadsAndPendingWithoutRunDate() throws IOException {
        Path stateFile = tempDir.resolve("state.json");
        Files.writeString(
                stateFile,
                "{\"schemaVersion\":2,\"lastShownAt\":{\"asset-a\":\"2026-12-01T10:00:00Z\"},"
                        + "\"uploadedAssets\":[{\"immichAssetId\":\"asset-a\",\"sinkId\":\"local-staging\","
                        + "\"sinkAssetId\":\"sink-asset-1\",\"batchId\":\"batch-1\","
                        + "\"uploadedAt\":\"2026-12-01T10:05:00Z\"}],"
                        + "\"pendingUploads\":[{\"immichAssetId\":\"asset-b\",\"sinkId\":\"local-staging\","
                        + "\"batchId\":\"batch-2\",\"startedAt\":\"2026-12-01T10:06:00Z\"}]}");
        JsonFileStateStore store = new JsonFileStateStore(stateFile, objectMapper);

        CuratorState state = store.load();

        assertEquals(1, state.uploadedAssets().size());
        assertEquals(1, state.pendingUploads().size());
        assertNull(state.lastSuccessfulRunDate());
        store.save(state, false);
        assertTrue(Files.readString(stateFile).contains("\"lastSuccessfulRunDate\""));
        assertEquals(state, store.load());
    }

    @Test
    void roundTripsBatchLifecycleMarkersAndMigratesV3() throws IOException {
        Path stateFile = tempDir.resolve("state.json");
        JsonFileStateStore store = new JsonFileStateStore(stateFile, objectMapper);
        Instant uploadedAt = Instant.parse("2026-12-01T10:05:00Z");
        CuratorState state = new CuratorState(
                Map.of("asset-a", uploadedAt),
                List.of(new UploadedAsset("asset-a", "local-staging", "sink-asset-1", "batch-1", uploadedAt)),
                List.of(),
                LocalDate.of(2026, 12, 22),
                List.of("batch-discarded"),
                List.of("batch-1"));

        store.save(state, false);
        CuratorState reloaded = new JsonFileStateStore(stateFile, objectMapper).load();
        assertEquals(state, reloaded);
        assertEquals(List.of("batch-discarded"), reloaded.discardedBatchIds());
        assertEquals(List.of("batch-1"), reloaded.reconciledBatchIds());

        String v3 = "{\"schemaVersion\":3,\"lastSuccessfulRunDate\":\"2026-12-22\","
                + "\"lastShownAt\":{\"asset-a\":\"2026-12-01T10:05:00Z\"},"
                + "\"uploadedAssets\":[{\"immichAssetId\":\"asset-a\",\"sinkId\":\"local-staging\","
                + "\"sinkAssetId\":\"sink-asset-1\",\"batchId\":\"batch-1\","
                + "\"uploadedAt\":\"2026-12-01T10:05:00Z\"}],"
                + "\"pendingUploads\":[]}";
        Files.writeString(stateFile, v3);

        CuratorState migrated = store.load();
        assertEquals(LocalDate.of(2026, 12, 22), migrated.lastSuccessfulRunDate());
        assertEquals(1, migrated.uploadedAssets().size());
        assertTrue(migrated.discardedBatchIds().isEmpty());
        assertTrue(migrated.reconciledBatchIds().isEmpty());

        store.save(migrated, false);
        String saved = Files.readString(stateFile);
        assertTrue(saved.contains("\"schemaVersion\" : 4"));
        assertTrue(saved.contains("\"discardedBatchIds\""));
        assertTrue(saved.contains("\"reconciledBatchIds\""));
        assertEquals(migrated, store.load());
    }

    @Test
    void rejectsInvalidBatchLifecycleMarkers() throws IOException {
        Path stateFile = tempDir.resolve("state.json");
        JsonFileStateStore store = new JsonFileStateStore(stateFile, objectMapper);
        String[] invalidV4 = {
                "{\"schemaVersion\":4,\"lastSuccessfulRunDate\":null,\"lastShownAt\":{},"
                        + "\"uploadedAssets\":[],\"pendingUploads\":[]}",
                "{\"schemaVersion\":4,\"lastSuccessfulRunDate\":null,\"lastShownAt\":{},"
                        + "\"uploadedAssets\":[],\"pendingUploads\":[],"
                        + "\"discardedBatchIds\":{},"
                        + "\"reconciledBatchIds\":[]}",
                "{\"schemaVersion\":4,\"lastSuccessfulRunDate\":null,\"lastShownAt\":{},"
                        + "\"uploadedAssets\":[],\"pendingUploads\":[],"
                        + "\"discardedBatchIds\":[\"\"],"
                        + "\"reconciledBatchIds\":[]}",
                "{\"schemaVersion\":4,\"lastSuccessfulRunDate\":null,\"lastShownAt\":{},"
                        + "\"uploadedAssets\":[],\"pendingUploads\":[],"
                        + "\"discardedBatchIds\":[\"a\",\"a\"],"
                        + "\"reconciledBatchIds\":[]}"
        };
        for (String invalidDocument : invalidV4) {
            Files.writeString(stateFile, invalidDocument);
            assertThrows(IllegalStateException.class, store::load, invalidDocument);
        }
    }

    @Test
    void exclusiveLockIsNonBlockingAndReleasedOnClose() {
        JsonFileStateStore store = new JsonFileStateStore(tempDir.resolve("state.json"), objectMapper);

        CuratorStateStore.RunLock lock = store.acquireLock();
        try {
            assertThrows(IllegalStateException.class, store::acquireLock);
        } finally {
            lock.close();
        }
        assertDoesNotThrow(() -> {
            try (CuratorStateStore.RunLock second = store.acquireLock()) {
                assertTrue(Files.isRegularFile(tempDir.resolve("state.json.lock")));
            }
        });
    }
}
