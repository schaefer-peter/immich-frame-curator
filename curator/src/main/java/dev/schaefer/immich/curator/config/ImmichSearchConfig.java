package dev.schaefer.immich.curator.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "immich.search")
public interface ImmichSearchConfig {

    @WithDefault("100")
    int maxPages();
}
