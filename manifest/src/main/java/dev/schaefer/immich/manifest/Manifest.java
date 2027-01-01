package dev.schaefer.immich.manifest;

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
        CleanupPolicy cleanupPolicy,
        List<ManifestItem> items) {

    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final String SINK_ID = "aura";

    public Manifest {
        items = items == null ? List.of() : List.copyOf(items);
        cleanupPolicy = cleanupPolicy == null ? CleanupPolicy.DEFAULT : cleanupPolicy;
    }
}
