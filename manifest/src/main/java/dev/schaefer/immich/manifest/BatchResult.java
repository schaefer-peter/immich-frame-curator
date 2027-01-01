package dev.schaefer.immich.manifest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BatchResult(
        int schemaVersion,
        String batchId,
        BatchStatus status,
        Instant startedAt,
        Instant finishedAt,
        List<BatchResultItem> items,
        CleanupStatus cleanupStatus,
        String cleanupError) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public BatchResult {
        items = items == null ? List.of() : List.copyOf(items);
        cleanupStatus = cleanupStatus == null ? CleanupStatus.DEFAULT : cleanupStatus;
    }

    public BatchResult(
            int schemaVersion,
            String batchId,
            BatchStatus status,
            Instant startedAt,
            Instant finishedAt,
            List<BatchResultItem> items) {
        this(
                schemaVersion,
                batchId,
                status,
                startedAt,
                finishedAt,
                items,
                CleanupStatus.DEFAULT,
                null);
    }
}
