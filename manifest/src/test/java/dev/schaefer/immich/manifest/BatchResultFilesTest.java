package dev.schaefer.immich.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class BatchResultFilesTest {

    private static final Instant STARTED_AT = Instant.parse("2026-12-22T12:00:00Z");
    private static final Instant FINISHED_AT = Instant.parse("2026-12-22T12:05:00Z");

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void rejectsUnsafeBatchIdsAndConfinesResultFilesToResultsDirectory() {
        Path resultsDir = tempDir.resolve("state/results");
        for (String unsafe : List.of("", "   ", "..", "../escape", "a/b", "a\\b", ".hidden", "batch 1")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> BatchResultFiles.resultFile(resultsDir, unsafe),
                    "batchId " + unsafe);
        }

        Path resultFile = BatchResultFiles.resultFile(resultsDir, "batch-1");
        assertEquals(resultsDir.toAbsolutePath().normalize().resolve("batch-1.json"), resultFile);
        assertTrue(resultFile.startsWith(resultsDir.toAbsolutePath().normalize()));
    }

    @Test
    void savesAndFindsVersionedResultWithCleanupFields() throws IOException {
        Path resultsDir = tempDir.resolve("state/results");
        BatchResult result = new BatchResult(
                BatchResult.CURRENT_SCHEMA_VERSION,
                "batch-1",
                BatchStatus.SUCCESS,
                STARTED_AT,
                FINISHED_AT,
                List.of(),
                CleanupStatus.FAILED,
                "cleanup failed");

        BatchResultFiles.save(resultsDir, result, objectMapper);

        assertTrue(Files.isRegularFile(resultsDir.resolve("batch-1.json")));
        assertEquals(result, BatchResultFiles.find(resultsDir, "batch-1", objectMapper).orElseThrow());
        assertTrue(BatchResultFiles.find(resultsDir, "batch-missing", objectMapper).isEmpty());
    }

    @Test
    void readsLegacyResultAndRejectsBlankOrMismatchedBatchIdAndMissingStatus() throws IOException {
        Path resultsDir = tempDir.resolve("state/results");
        Files.createDirectories(resultsDir);
        Path resultFile = resultsDir.resolve("batch-old.json");
        Files.writeString(
                resultFile,
                """
                {
                  "schemaVersion": 1,
                  "batchId": "batch-old",
                  "status": "success",
                  "startedAt": "2026-12-22T12:00:00Z",
                  "finishedAt": "2026-12-22T12:05:00Z",
                  "items": []
                }
                """);

        BatchResult legacy = BatchResultFiles.find(resultsDir, "batch-old", objectMapper).orElseThrow();
        assertEquals(BatchStatus.SUCCESS, legacy.status());
        assertEquals(CleanupStatus.SKIPPED, legacy.cleanupStatus());

        Files.writeString(resultFile, """
                {"schemaVersion":1,"batchId":"batch-old","status":"success","items":[]}
                """);
        assertThrows(
                IllegalStateException.class,
                () -> BatchResultFiles.read(resultFile, "other-batch", objectMapper));
        Path mismatched = resultsDir.resolve("expected.json");
        Files.writeString(mismatched, """
                {"schemaVersion":1,"batchId":"batch-old","status":"success","items":[]}
                """);
        assertThrows(
                IllegalStateException.class,
                () -> BatchResultFiles.read(mismatched, "expected", objectMapper));

        Path blankBatch = resultsDir.resolve("blank.json");
        Files.writeString(blankBatch, """
                {"schemaVersion":1,"batchId":"","status":"success","items":[]}
                """);
        assertThrows(
                IllegalStateException.class,
                () -> BatchResultFiles.read(blankBatch, "blank", objectMapper));

        Path noStatus = resultsDir.resolve("nostatus.json");
        Files.writeString(noStatus, """
                {"schemaVersion":1,"batchId":"nostatus","items":[]}
                """);
        assertThrows(
                IllegalStateException.class,
                () -> BatchResultFiles.read(noStatus, "nostatus", objectMapper));
    }
}
