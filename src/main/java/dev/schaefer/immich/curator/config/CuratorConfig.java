package dev.schaefer.immich.curator.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.nio.file.Path;
import java.util.Optional;

@ConfigMapping(prefix = "curator")
public interface CuratorConfig {

    Staging staging();

    @WithDefault("./data/state.json")
    Path stateFile();

    @WithDefault("UTC")
    String timezone();

    @WithDefault("30")
    int cooldownDays();

    @WithDefault("10")
    int dedupWindowMinutes();

    @WithDefault("1")
    int maxPerSeries();

    @WithDefault("14")
    int windowDays();

    @WithDefault("30")
    int batchSize();

    @WithDefault("false")
    boolean includeFavoritesOnly();

    @WithDefault("true")
    boolean excludeVideos();

    Optional<Integer> minWidth();

    Optional<Integer> minHeight();

    interface Staging {
        @WithDefault("./staging")
        Path directory();
    }
}
