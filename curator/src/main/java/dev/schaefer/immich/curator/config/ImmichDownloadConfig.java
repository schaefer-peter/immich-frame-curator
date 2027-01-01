package dev.schaefer.immich.curator.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "immich.download")
public interface ImmichDownloadConfig {

    @WithDefault("3")
    int maxAttempts();

    @WithDefault("500")
    long retryDelayMs();
}
