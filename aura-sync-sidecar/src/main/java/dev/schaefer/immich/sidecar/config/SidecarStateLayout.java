package dev.schaefer.immich.sidecar.config;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Single source of truth for the writable sidecar state directory layout. The layout names are
 * also documented in the README and ADR 0002.
 */
public final class SidecarStateLayout {

    public static final String SIDECAR_DIRECTORY = "sidecar";
    public static final String STATE_FILE = "state.json";
    public static final String TOKEN_CACHE_FILE = "aura-token.json";
    public static final String RUN_LOCK_FILE = "run.lock";
    public static final String RESULTS_DIRECTORY = "results";

    private SidecarStateLayout() {
    }

    public static Path stateFile(Path stateDir) {
        return sidecarDirectory(stateDir).resolve(STATE_FILE);
    }

    public static Path defaultTokenCacheFile(Path stateDir) {
        return sidecarDirectory(stateDir).resolve(TOKEN_CACHE_FILE);
    }

    public static Path runLockFile(Path stateDir) {
        return sidecarDirectory(stateDir).resolve(RUN_LOCK_FILE);
    }

    public static Path resultsDirectory(Path stateDir) {
        return normalize(stateDir).resolve(RESULTS_DIRECTORY);
    }

    public static Path sidecarDirectory(Path stateDir) {
        return normalize(stateDir).resolve(SIDECAR_DIRECTORY);
    }

    private static Path normalize(Path stateDir) {
        return Objects.requireNonNull(stateDir, "stateDir").toAbsolutePath().normalize();
    }
}
