package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.schaefer.immich.sidecar.adapters.state.JsonSidecarStateStore;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JsonSidecarStateStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void missingStateFileReturnsEmptyState() {
        JsonSidecarStateStore store = new JsonSidecarStateStore(tempDir.resolve("state"));

        SidecarState state = store.load();

        assertEquals(SidecarState.CURRENT_SCHEMA_VERSION, state.schemaVersion());
        assertTrue(state.trackedAssets().isEmpty());
    }

    @Test
    void corruptJsonFailsClearly() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path stateFile = stateDir.resolve("sidecar/state.json");
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, "{not valid json");

        JsonSidecarStateStore store = new JsonSidecarStateStore(stateDir);

        IllegalStateException failure = assertThrows(IllegalStateException.class, store::load);
        assertTrue(failure.getMessage().contains("Failed to read sidecar state"), failure.getMessage());
        assertTrue(failure.getMessage().contains(stateFile.toString()), failure.getMessage());
    }

    @Test
    void unsupportedSchemaVersionFailsClearly() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path stateFile = stateDir.resolve("sidecar/state.json");
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, "{\"schemaVersion\":99,\"trackedAssets\":[]}");

        JsonSidecarStateStore store = new JsonSidecarStateStore(stateDir);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, store::load);
        assertTrue(failure.getMessage().contains("Unsupported sidecar state schemaVersion: 99"),
                failure.getMessage());
    }

    @Test
    void directoryAtStateFilePathFailsInsteadOfReturningEmptyState() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path stateFile = stateDir.resolve("sidecar/state.json");
        Files.createDirectories(stateFile);

        JsonSidecarStateStore store = new JsonSidecarStateStore(stateDir);

        IllegalStateException failure = assertThrows(IllegalStateException.class, store::load);
        assertTrue(failure.getMessage().contains("not a readable regular file"), failure.getMessage());
        assertTrue(failure.getMessage().contains(stateFile.toString()), failure.getMessage());
    }

    @Test
    void unreadableStateFileFailsInsteadOfReturningEmptyState() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path stateFile = stateDir.resolve("sidecar/state.json");
        Files.createDirectories(stateFile.getParent());
        Files.writeString(stateFile, "{\"schemaVersion\":1,\"trackedAssets\":[]}");
        Files.setPosixFilePermissions(stateFile, PosixFilePermissions.fromString("---------"));
        try {
            assumeTrue(!Files.isReadable(stateFile), "running with privileges that bypass file permissions");
            JsonSidecarStateStore store = new JsonSidecarStateStore(stateDir);

            IllegalStateException failure = assertThrows(IllegalStateException.class, store::load);
            assertTrue(failure.getMessage().contains("not a readable regular file"),
                    failure.getMessage());
        } finally {
            Files.setPosixFilePermissions(stateFile, PosixFilePermissions.fromString("rw-------"));
        }
    }
}
