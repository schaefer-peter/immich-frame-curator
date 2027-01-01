package dev.schaefer.immich.sidecar.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.nio.file.Path;
import java.util.Optional;

@ConfigMapping(prefix = "sidecar")
public interface SidecarConfig {

    @WithDefault("/staging")
    Path stagingDir();

    @WithDefault("/state")
    Path stateDir();

    @WithDefault("/export")
    Path exportDir();

    Optional<String> adapter();
}
