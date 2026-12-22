package dev.schaefer.immich.curator.adapters.state;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.UploadedAsset;
import dev.schaefer.immich.curator.ports.CuratorStateStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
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
                Map.of("asset-a", new UploadedAsset("sink-asset-1", "batch-1", uploadedAt)));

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
            "{\"schemaVersion\":1,\"sinkId\":\"local-staging\",\"updatedAt\":\"2026-12-01T00:00:00Z\",\"assets\":[]}",
            "{\"schemaVersion\":2,\"lastShownAt\":{},\"uploadedAssets\":{}}",
            "{\"schemaVersion\":1,\"lastShownAt\":{},\"uploadedAssets\":{},\"extra\":true}",
            "{\"schemaVersion\":1,\"lastShownAt\":[],\"uploadedAssets\":{}}",
            "{\"lastShownAt\":{}}",
            "{\"schemaVersion\":1,\"lastShownAt\":{\"a\":null},\"uploadedAssets\":{}}",
            "{\"schemaVersion\":1,\"lastShownAt\":{},\"uploadedAssets\":{\"a\":{}}}",
            "{\"schemaVersion\":1,\"lastShownAt\":{},\"uploadedAssets\":{\"a\":{\"sinkAssetId\":\"s\",\"uploadedAt\":\"2026-12-01T10:05:00Z\"}}}",
            "{\"lastShownAt\":"
        };

        for (String invalidDocument : invalidDocuments) {
            Files.writeString(stateFile, invalidDocument);
            assertThrows(IllegalStateException.class, store::load, invalidDocument);
            assertEquals(invalidDocument, Files.readString(stateFile));
        }
    }

    @Test
    void loadsLegacyUnversionedStateAndWritesSchemaVersionOnSave() throws IOException {
        Path stateFile = tempDir.resolve("state.json");
        Files.writeString(
                stateFile,
                "{\"lastShownAt\":{\"asset-a\":\"2026-12-01T10:00:00Z\"},"
                        + "\"uploadedAssets\":{\"asset-a\":{\"sinkAssetId\":\"sink-asset-1\","
                        + "\"batchId\":\"batch-1\",\"uploadedAt\":\"2026-12-01T10:05:00Z\"}}}");
        JsonFileStateStore store = new JsonFileStateStore(stateFile, objectMapper);

        CuratorState state = store.load();

        assertEquals(Instant.parse("2026-12-01T10:00:00Z"), state.lastShownAt().get("asset-a"));
        assertEquals("sink-asset-1", state.uploadedAssets().get("asset-a").sinkAssetId());

        store.save(state, false);
        String saved = Files.readString(stateFile);
        assertTrue(saved.contains("\"schemaVersion\""));
        assertEquals(state, store.load());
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
