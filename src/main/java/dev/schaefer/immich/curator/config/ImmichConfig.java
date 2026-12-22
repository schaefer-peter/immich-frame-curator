package dev.schaefer.immich.curator.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.util.Optional;

@ConfigMapping(prefix = "immich")
public interface ImmichConfig {

    @WithDefault("http://localhost:2283")
    String baseUrl();

    Optional<String> apiKey();
}
