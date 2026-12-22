package dev.schaefer.immich.curator.adapters.state;

import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.ports.CuratorStateStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Objects;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class JsonFileStateStore implements CuratorStateStore {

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
            CuratorState state = objectMapper.readValue(stateFile.toFile(), CuratorState.class);
            return state == null ? CuratorState.empty() : state;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Failed to read curator state from " + stateFile, failure);
        }
    }

    @Override
    public void save(CuratorState state, boolean dryRun) {
        Objects.requireNonNull(state, "state");
        if (dryRun) {
            return;
        }
        Path parent = stateFile.getParent();
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temporary = Files.createTempFile(parent, ".state-", ".tmp");
            try {
                objectMapper.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), state);
                moveReplacing(temporary, stateFile);
            } catch (IOException | RuntimeException failure) {
                Files.deleteIfExists(temporary);
                throw failure;
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("Failed to write curator state to " + stateFile, failure);
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
