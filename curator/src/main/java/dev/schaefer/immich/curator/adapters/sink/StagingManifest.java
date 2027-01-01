package dev.schaefer.immich.curator.adapters.sink;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import dev.schaefer.immich.curator.domain.FrameAsset;
import java.time.Instant;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record StagingManifest(
        int schemaVersion,
        String sinkId,
        Instant updatedAt,
        List<FrameAsset> assets) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public StagingManifest {
        assets = assets == null ? List.of() : List.copyOf(assets);
    }
}
