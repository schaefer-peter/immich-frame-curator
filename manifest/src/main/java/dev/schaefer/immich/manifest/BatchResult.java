package dev.schaefer.immich.manifest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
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
        String cleanupError,
        boolean dryRun) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    public BatchResult {
        items = items == null ? List.of() : List.copyOf(items);
        cleanupStatus = cleanupStatus == null ? CleanupStatus.DEFAULT : cleanupStatus;
    }

    @JsonCreator
    public static BatchResult fromJson(
            @JsonProperty("schemaVersion") int schemaVersion,
            @JsonProperty("batchId") String batchId,
            @JsonProperty("status") BatchStatus status,
            @JsonProperty("startedAt") Instant startedAt,
            @JsonProperty("finishedAt") Instant finishedAt,
            @JsonProperty("items") List<BatchResultItem> items,
            @JsonProperty("cleanupStatus") CleanupStatus cleanupStatus,
            @JsonProperty("cleanupError") String cleanupError,
            @JsonProperty("dryRun") Boolean dryRun) {
        return new BatchResult(
                schemaVersion,
                batchId,
                status,
                startedAt,
                finishedAt,
                items,
                cleanupStatus,
                cleanupError,
                Boolean.TRUE.equals(dryRun));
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
                null,
                false);
    }

    public BatchResult(
            int schemaVersion,
            String batchId,
            BatchStatus status,
            Instant startedAt,
            Instant finishedAt,
            List<BatchResultItem> items,
            CleanupStatus cleanupStatus,
            String cleanupError) {
        this(
                schemaVersion,
                batchId,
                status,
                startedAt,
                finishedAt,
                items,
                cleanupStatus,
                cleanupError,
                false);
    }
}
