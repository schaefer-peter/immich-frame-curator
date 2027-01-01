package dev.schaefer.immich.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ResultSchemaTest {

    private static final Instant STARTED_AT = Instant.parse("2026-12-22T12:00:00Z");
    private static final Instant FINISHED_AT = Instant.parse("2026-12-22T12:05:00Z");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void batchResultRoundTripsThroughJsonWithCanonicalStatusValues() {
        BatchResult result = new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                "batch-1",
                BatchStatus.PARTIAL,
                STARTED_AT,
                FINISHED_AT,
                List.of(
                        new BatchResultItem(
                                "asset-a",
                                "local-a",
                                "aura-a",
                                ItemStatus.UPLOADED,
                                1,
                                null,
                                STARTED_AT,
                                FINISHED_AT),
                        new BatchResultItem(
                                "asset-b",
                                "local-b",
                                null,
                                ItemStatus.SKIPPED,
                                0,
                                "already uploaded",
                                STARTED_AT,
                                FINISHED_AT),
                        new BatchResultItem(
                                "asset-c",
                                "local-c",
                                null,
                                ItemStatus.FAILED,
                                3,
                                "http 500",
                                STARTED_AT,
                                FINISHED_AT)));

        String json = objectMapper.writeValueAsString(result);
        JsonNode root = objectMapper.readTree(json);

        assertEquals(1, root.get("schemaVersion").asInt());
        assertEquals("batch-1", root.get("batchId").asString());
        assertEquals("partial", root.get("status").asString());
        assertEquals("uploaded", root.get("items").get(0).get("status").asString());
        assertEquals("skipped", root.get("items").get(1).get("status").asString());
        assertEquals("failed", root.get("items").get(2).get("status").asString());
        assertEquals(result, objectMapper.readValue(json, BatchResult.class));
    }

    @Test
    void batchStatusesSerializeWithCanonicalValues() {
        for (BatchStatus status : BatchStatus.values()) {
            String json = objectMapper.writeValueAsString(status);
            assertEquals("\"" + status.value() + "\"", json);
            assertEquals(status, BatchStatus.fromValue(status.value()));
        }
        assertEquals(
                List.of("success", "partial", "failed", "discarded"),
                java.util.Arrays.stream(BatchStatus.values()).map(BatchStatus::value).toList());
        assertThrows(IllegalArgumentException.class, () -> BatchStatus.fromValue("unknown"));
    }

    @Test
    void itemStatusesSerializeWithCanonicalValues() {
        for (ItemStatus status : ItemStatus.values()) {
            String json = objectMapper.writeValueAsString(status);
            assertEquals("\"" + status.value() + "\"", json);
            assertEquals(status, ItemStatus.fromValue(status.value()));
        }
        assertEquals(
                List.of("uploaded", "skipped", "failed"),
                java.util.Arrays.stream(ItemStatus.values()).map(ItemStatus::value).toList());
        assertThrows(IllegalArgumentException.class, () -> ItemStatus.fromValue("unknown"));
    }

    @Test
    void resultRecordsDefensivelyCopyItemsAndIgnoreUnknownFields() {
        BatchResultItem item = new BatchResultItem(
                "asset-a",
                "local-a",
                "aura-a",
                ItemStatus.UPLOADED,
                1,
                null,
                STARTED_AT,
                FINISHED_AT);
        BatchResult result = new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                "batch-1",
                BatchStatus.SUCCESS,
                STARTED_AT,
                FINISHED_AT,
                List.of(item));

        assertTrue(result.items().contains(item));
        BatchResult parsed = objectMapper.readValue(
                """
                {
                  "schemaVersion": 1,
                  "batchId": "batch-1",
                  "status": "discarded",
                  "startedAt": "2026-12-22T12:00:00Z",
                  "finishedAt": "2026-12-22T12:05:00Z",
                  "items": [],
                  "futureField": "ignored"
                }
                """,
                BatchResult.class);
        assertEquals(BatchStatus.DISCARDED, parsed.status());
        assertTrue(parsed.items().isEmpty());
    }

    @Test
    void cleanupOutcomeFieldsRoundTripWithCanonicalValues() {
        for (CleanupStatus status : CleanupStatus.values()) {
            String json = objectMapper.writeValueAsString(status);
            assertEquals("\"" + status.value() + "\"", json);
            assertEquals(status, CleanupStatus.fromValue(status.value()));
        }
        assertEquals(
                List.of("skipped", "succeeded", "failed"),
                java.util.Arrays.stream(CleanupStatus.values()).map(CleanupStatus::value).toList());

        BatchResult result = new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                "batch-1",
                BatchStatus.SUCCESS,
                STARTED_AT,
                FINISHED_AT,
                List.of(),
                CleanupStatus.FAILED,
                "remove_asset failed for sink-old");
        String json = objectMapper.writeValueAsString(result);
        JsonNode root = objectMapper.readTree(json);

        assertEquals("failed", root.get("cleanupStatus").asString());
        assertEquals("remove_asset failed for sink-old", root.get("cleanupError").asString());
        assertEquals(result, objectMapper.readValue(json, BatchResult.class));
    }

    @Test
    void dryRunFlagIsBackwardCompatibleAndSerialized() {
        BatchResult legacy = objectMapper.readValue(
                """
                {
                  "schemaVersion": 1,
                  "batchId": "batch-old",
                  "status": "success",
                  "startedAt": "2026-12-22T12:00:00Z",
                  "finishedAt": "2026-12-22T12:05:00Z",
                  "items": []
                }
                """,
                BatchResult.class);
        assertFalse(legacy.dryRun());

        BatchResult dryRun = objectMapper.readValue(
                """
                {
                  "schemaVersion": 1,
                  "batchId": "batch-dry",
                  "status": "success",
                  "dryRun": true,
                  "startedAt": "2026-12-22T12:00:00Z",
                  "finishedAt": "2026-12-22T12:05:00Z",
                  "items": []
                }
                """,
                BatchResult.class);
        assertEquals(true, dryRun.dryRun());
        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(dryRun));
        assertEquals(true, json.get("dryRun").asBoolean());
    }

    @Test
    void legacyResultWithoutCleanupFieldsParsesWithSkippedCleanupStatus() {
        BatchResult parsed = objectMapper.readValue(
                """
                {
                  "schemaVersion": 1,
                  "batchId": "batch-old",
                  "status": "success",
                  "startedAt": "2026-12-22T12:00:00Z",
                  "finishedAt": "2026-12-22T12:05:00Z",
                  "items": []
                }
                """,
                BatchResult.class);

        assertEquals(BatchStatus.SUCCESS, parsed.status());
        assertEquals(CleanupStatus.SKIPPED, parsed.cleanupStatus());
        assertNull(parsed.cleanupError());
        assertEquals(new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                "batch-old",
                BatchStatus.SUCCESS,
                STARTED_AT,
                FINISHED_AT,
                List.of()), parsed);
    }
}
