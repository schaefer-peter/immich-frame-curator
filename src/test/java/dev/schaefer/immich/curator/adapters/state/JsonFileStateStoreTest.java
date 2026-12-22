package dev.schaefer.immich.curator.adapters.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.UploadedAsset;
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
}
