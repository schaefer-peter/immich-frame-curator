package dev.schaefer.immich.curator.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.nio.file.Path;
import java.util.Optional;

@ConfigMapping(prefix = "curator")
public interface BatchLifecycleConfig {

    /**
     * Directory containing sidecar per-batch result files named {@code <batchId>.json}.
     * When unset, the curator derives it from the curator state file location: a state
     * file at {@code /state/curator/state.json} uses {@code /state/results}, matching the
     * sidecar's {@code <stateDir>/results}; otherwise {@code results} next to the state file.
     */
    Optional<Path> sidecarResultsDir();

    /**
     * Number of successful batch directories retained under {@code <staging>/batches}.
     * Pruning only runs after the current manifest's batch has a successful sidecar result.
     */
    @WithDefault("1")
    int stagingRetention();
}
