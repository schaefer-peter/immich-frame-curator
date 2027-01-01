package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.sidecar.adapters.state.FileBatchResultStore;
import dev.schaefer.immich.sidecar.application.SidecarRunResult;
import dev.schaefer.immich.sidecar.application.SidecarRunSettings;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SidecarServiceRetryTest {

    @TempDir
    Path tempDir;

    @Test
    void retriesRetryableFailuresWithConfiguredBackoffAndReportsAttempts() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-retry", List.of("asset-a"));
        List<Long> sleeps = new ArrayList<>();
        List<String> calls = new ArrayList<>();
        UploadPort port = port(attempted -> {
            calls.add(attempted);
            return switch (calls.size()) {
                case 1 -> UploadOutcome.retryableFailure("HTTP 429", 1);
                case 2 -> UploadOutcome.retryableFailure("HTTP 503", 1);
                default -> UploadOutcome.uploaded("sink-a");
            };
        });
        SidecarRunSettings settings = new SidecarRunSettings(
                150, 3, List.of(2000L, 4000L, 8000L), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, sleeps)
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(BatchStatus.SUCCESS, run.result().status());
        BatchResultItemAssertion.assertItem(run.result(), 0, ItemStatus.UPLOADED, "sink-a", 3, null);
        assertEquals(List.of("asset-a", "asset-a", "asset-a"), calls);
        assertEquals(List.of(2000L, 4000L), sleeps);
    }

    @Test
    void defaultSettingsAttemptThreeTimesWithReachableTwoAndFourSecondBackoff() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-default-retry", List.of("asset-a"));
        List<Long> sleeps = new ArrayList<>();
        List<String> calls = new ArrayList<>();
        UploadPort port = port(attempted -> {
            calls.add(attempted);
            return UploadOutcome.retryableFailure("HTTP 429", 1);
        });

        SidecarRunResult run = SidecarTestSupport.service(
                        stateDir, SidecarRunSettings.defaults(), sleeps)
                .run(stagingDir, port);

        assertEquals(2, run.exitCode());
        assertEquals(BatchStatus.PARTIAL, run.result().status());
        assertEquals(List.of("asset-a", "asset-a", "asset-a"), calls);
        assertEquals(List.of(2000L, 4000L), sleeps);
        BatchResultItemAssertion.assertItem(run.result(), 0, ItemStatus.FAILED, null, 3, "HTTP 429");
    }

    @Test
    void usesFullBackoffScheduleWhenMoreAttemptsAreConfigured() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-retry-4", List.of("asset-a"));
        List<Long> sleeps = new ArrayList<>();
        List<String> calls = new ArrayList<>();
        UploadPort port = port(attempted -> {
            calls.add(attempted);
            if (calls.size() < 4) {
                return UploadOutcome.retryableFailure("network error", 1);
            }
            return UploadOutcome.uploaded("sink-a");
        });
        SidecarRunSettings settings = new SidecarRunSettings(
                0, 4, List.of(2000L, 4000L, 8000L), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, sleeps)
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(BatchStatus.SUCCESS, run.result().status());
        BatchResultItemAssertion.assertItem(run.result(), 0, ItemStatus.UPLOADED, "sink-a", 4, null);
        assertEquals(List.of(2000L, 4000L, 8000L), sleeps);
    }

    @Test
    void permanentFailureStopsBatchImmediatelyWithoutRetryOrDelay() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(
                stagingDir, "batch-permanent", List.of("asset-a", "asset-b", "asset-c"));
        List<Long> sleeps = new ArrayList<>();
        List<String> calls = new ArrayList<>();
        UploadPort port = port(attempted -> {
            calls.add(attempted);
            return UploadOutcome.failed("selection rejected");
        });
        SidecarRunSettings settings = new SidecarRunSettings(
                2000, 3, List.of(2000L, 4000L, 8000L), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, sleeps)
                .run(stagingDir, port);

        assertEquals(2, run.exitCode());
        assertEquals(BatchStatus.PARTIAL, run.result().status());
        assertEquals(List.of("asset-a"), calls);
        assertTrue(sleeps.isEmpty(), sleeps.toString());
        BatchResultItemAssertion.assertItem(run.result(), 0, ItemStatus.FAILED, null, 1, "selection rejected");
        BatchResultItemAssertion.assertItem(
                run.result(), 1, ItemStatus.SKIPPED, null, 0, "not attempted after earlier item failure");
        BatchResultItemAssertion.assertItem(
                run.result(), 2, ItemStatus.SKIPPED, null, 0, "not attempted after earlier item failure");
    }

    @Test
    void exhaustedRetryableFailureStopsBatchAndWritesPartialResult() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(
                stagingDir, "batch-exhausted", List.of("asset-a", "asset-b", "asset-c"));
        List<Long> sleeps = new ArrayList<>();
        List<String> calls = new ArrayList<>();
        UploadPort port = port(attempted -> {
            calls.add(attempted);
            if ("asset-a".equals(attempted)) {
                long priorAttempts = calls.stream().filter("asset-a"::equals).count();
                if (priorAttempts < 3) {
                    return UploadOutcome.retryableFailure("HTTP 500", 1);
                }
                return UploadOutcome.uploaded("sink-asset-a");
            }
            if ("asset-b".equals(attempted)) {
                return UploadOutcome.retryableFailure("HTTP 503", 1);
            }
            return UploadOutcome.uploaded("sink-" + attempted);
        });
        SidecarRunSettings settings = new SidecarRunSettings(
                150, 3, List.of(2000L, 4000L, 8000L), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, sleeps)
                .run(stagingDir, port);

        assertEquals(2, run.exitCode());
        assertEquals(BatchStatus.PARTIAL, run.result().status());
        assertEquals(
                List.of("asset-a", "asset-a", "asset-a", "asset-b", "asset-b", "asset-b"),
                calls);
        assertEquals(List.of(2000L, 4000L, 150L, 2000L, 4000L), sleeps);
        BatchResultItemAssertion.assertItem(run.result(), 0, ItemStatus.UPLOADED, "sink-asset-a", 3, null);
        BatchResultItemAssertion.assertItem(run.result(), 1, ItemStatus.FAILED, null, 3, "HTTP 503");
        BatchResultItemAssertion.assertItem(
                run.result(), 2, ItemStatus.SKIPPED, null, 0, "not attempted after earlier item failure");
    }

    @Test
    void uploadsSequentiallyWithConfiguredDelayBetweenAssets() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        SidecarTestSupport.writeManifest(stagingDir, "batch-paced", List.of("asset-a", "asset-b", "asset-c"));
        List<Long> sleeps = new ArrayList<>();
        List<String> calls = new ArrayList<>();
        UploadPort port = port(attempted -> {
            calls.add(attempted);
            return UploadOutcome.uploaded("sink-" + attempted);
        });
        SidecarRunSettings settings = new SidecarRunSettings(
                2000, 3, List.of(2000L, 4000L, 8000L), 1.0);

        SidecarRunResult run = SidecarTestSupport.service(stateDir, settings, sleeps)
                .run(stagingDir, port);

        assertEquals(0, run.exitCode());
        assertEquals(BatchStatus.SUCCESS, run.result().status());
        assertEquals(List.of("asset-a", "asset-b", "asset-c"), calls);
        assertEquals(List.of(2000L, 2000L), sleeps);
        BatchResult result = new FileBatchResultStore(stateDir).find("batch-paced").orElseThrow();
        assertEquals(3, result.items().size());
        assertEquals(ItemStatus.UPLOADED, result.items().get(2).status());
        assertNull(result.items().get(2).error());
    }

    private static UploadPort port(java.util.function.Function<String, UploadOutcome> handler) {
        return new UploadPort() {
            @Override
            public String adapterName() {
                return "fake";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                return handler.apply(request.item().assetId());
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return CleanupOutcome.success(Set.of());
            }
        };
    }

    private static final class BatchResultItemAssertion {

        private BatchResultItemAssertion() {
        }

        static void assertItem(
                BatchResult result,
                int index,
                ItemStatus expectedStatus,
                String expectedSinkAssetId,
                int expectedAttempts,
                String expectedError) {
            var item = result.items().get(index);
            assertEquals(expectedStatus, item.status());
            assertEquals(expectedSinkAssetId, item.sinkAssetId());
            assertEquals(expectedAttempts, item.attempts());
            assertEquals(expectedError, item.error());
        }
    }
}
