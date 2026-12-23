package dev.schaefer.immich.curator.adapters.sink;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record Manifest(
        int schemaVersion,
        String batchId,
        Instant generatedAt,
        String sinkId,
        boolean dryRun,
        ManifestWindow window,
        String cleanupPolicy,
        List<ManifestItem> items) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public Manifest {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
