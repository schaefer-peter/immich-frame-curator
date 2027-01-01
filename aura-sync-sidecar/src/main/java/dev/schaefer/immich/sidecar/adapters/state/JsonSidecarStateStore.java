package dev.schaefer.immich.sidecar.adapters.state;

import dev.schaefer.immich.manifest.AtomicFiles;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.ports.SidecarStateStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class JsonSidecarStateStore implements SidecarStateStore {

    private static final String STATE_SUBDIRECTORY = "sidecar";
    private static final String STATE_FILE = "state.json";

    private final Path stateFile;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Inject
    public JsonSidecarStateStore(SidecarConfig config) {
        this(config.stateDir());
    }

    public JsonSidecarStateStore(Path stateDir) {
        Path normalized = Objects.requireNonNull(stateDir, "stateDir")
                .toAbsolutePath()
                .normalize();
        this.stateFile = normalized.resolve(STATE_SUBDIRECTORY).resolve(STATE_FILE);
    }

    @Override
    public SidecarState load() {
        if (Files.notExists(stateFile)) {
            return SidecarState.empty();
        }
        if (!Files.isRegularFile(stateFile) || !Files.isReadable(stateFile)) {
            throw new IllegalStateException(
                    "Sidecar state path is not a readable regular file: " + stateFile);
        }
        SidecarState state;
        try {
            state = objectMapper.readValue(stateFile.toFile(), SidecarState.class);
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to read sidecar state: " + stateFile, failure);
        }
        if (state == null) {
            throw new IllegalStateException("Sidecar state must not be null: " + stateFile);
        }
        if (state.schemaVersion() != SidecarState.CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException(
                    "Unsupported sidecar state schemaVersion: " + state.schemaVersion());
        }
        return state;
    }

    @Override
    public void save(SidecarState state) {
        Objects.requireNonNull(state, "state");
        try {
            AtomicFiles.writeJson(stateFile, state, objectMapper);
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to write sidecar state: " + stateFile, failure);
        }
    }
}
