package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.BatchResult;
import dev.schaefer.immich.manifest.BatchStatus;
import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.manifest.ManifestWriter;
import dev.schaefer.immich.sidecar.adapters.state.FileBatchResultStore;
import dev.schaefer.immich.sidecar.adapters.state.JsonSidecarStateStore;
import dev.schaefer.immich.sidecar.adapters.upload.UploadPortFactory;
import dev.schaefer.immich.sidecar.application.SidecarRunSettings;
import dev.schaefer.immich.sidecar.application.SidecarService;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.domain.SidecarState;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class SidecarMainTest {

    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");
    private static final Instant GENERATED_AT = Instant.parse("2026-12-22T11:00:00Z");
    private static final Instant CAPTURED_AT = Instant.parse("2025-12-22T10:00:00Z");
    private static final LocalDate CAPTURE_DATE = LocalDate.of(2025, 12, 22);
    private static final LocalDate REFERENCE_DATE = LocalDate.of(2026, 12, 22);

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void pipelineUploadsPreparedJpegBytesInsteadOfRawStagedOriginal() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        byte[] original = TestImages.png(2500, 1250);
        writeFixture(stagingDir, "batch-prepared", List.of("asset-a"), original, 2500, 1250);
        List<PreparedImage> uploadedImages = new ArrayList<>();
        UploadPort capturingPort = new UploadPort() {
            @Override
            public String adapterName() {
                return "capturing";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                uploadedImages.add(request.image());
                return UploadOutcome.uploaded("sink-1");
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return CleanupOutcome.success(Set.of());
            }
        };
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                return capturingPort;
            }
        };

        RunResult run = runMain(
                new TestConfig(stagingDir, stateDir, Optional.of("dry-run")), factory);

        assertEquals(0, run.exitCode(), run.err());
        assertEquals(1, uploadedImages.size());
        PreparedImage image = uploadedImages.get(0);
        assertEquals("image/jpeg", image.contentType());
        assertEquals(2048, image.width());
        assertEquals(1024, image.height());
        byte[] bytes = image.bytes();
        assertEquals((byte) 0xFF, bytes[0]);
        assertEquals((byte) 0xD8, bytes[1]);
        assertFalse(bytes.length == original.length);
        assertArrayEquals(
                original,
                Files.readAllBytes(stagingDir.resolve("batches/batch-prepared/asset-a.jpg")));
        BufferedImage decoded = TestImages.decode(bytes);
        assertEquals(2048, decoded.getWidth());
        assertEquals(1024, decoded.getHeight());
    }

    @Test
    void malformedStagedImageFailsItemAndWritesPartialResultWithoutCallingUpload() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        Manifest manifest = writeFixture(
                stagingDir,
                "batch-malformed",
                List.of("asset-bad", "asset-good"),
                "not-an-image".getBytes(StandardCharsets.UTF_8),
                40,
                30);
        AtomicInteger uploadCalls = new AtomicInteger();
        UploadPort port = new UploadPort() {
            @Override
            public String adapterName() {
                return "counting";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                uploadCalls.incrementAndGet();
                return UploadOutcome.uploaded("sink-1");
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return CleanupOutcome.success(Set.of());
            }
        };
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                return port;
            }
        };

        RunResult run = runMain(
                new TestConfig(stagingDir, stateDir, Optional.of("dry-run")), factory);

        assertEquals(2, run.exitCode(), run.err());
        assertEquals(0, uploadCalls.get());
        BatchResult result = objectMapper.readValue(
                stateDir.resolve("results/" + manifest.batchId() + ".json").toFile(),
                BatchResult.class);
        assertEquals(BatchStatus.PARTIAL, result.status());
        assertEquals(ItemStatus.FAILED, result.items().get(0).status());
        assertNotNull(result.items().get(0).error());
        assertTrue(result.items().get(0).error().toLowerCase().contains("image"), result.items().get(0).error());
        assertNull(result.items().get(0).sinkAssetId());
        assertEquals(0, result.items().get(0).attempts());
        assertEquals(ItemStatus.SKIPPED, result.items().get(1).status());
        assertEquals(0, result.items().get(1).attempts());
    }

    @Test
    void dryRunAdapterProcessesValidFixtureAndWritesPerBatchResultAndState() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        Manifest manifest = writeFixture(stagingDir, "batch-1", List.of("asset-a", "asset-b"));
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("dry-run"));

        RunResult run = runMain(config, new UploadPortFactory());

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.out().contains("Adapter: dry-run"), run.out());
        assertTrue(run.out().contains("Batch: batch-1"), run.out());
        assertTrue(run.out().contains("Status: success"), run.out());

        Path resultFile = stateDir.resolve("results/batch-1.json");
        assertTrue(Files.isRegularFile(resultFile));
        BatchResult result = objectMapper.readValue(resultFile.toFile(), BatchResult.class);
        assertEquals(BatchResult.CURRENT_SCHEMA_VERSION, result.schemaVersion());
        assertEquals(manifest.batchId(), result.batchId());
        assertEquals(BatchStatus.SUCCESS, result.status());
        assertTrue(result.dryRun());
        assertEquals(dev.schaefer.immich.manifest.CleanupStatus.SKIPPED, result.cleanupStatus());
        assertEquals(NOW, result.startedAt());
        assertEquals(NOW, result.finishedAt());
        assertEquals(2, result.items().size());
        assertEquals(ItemStatus.UPLOADED, result.items().get(0).status());
        assertEquals("asset-a", result.items().get(0).assetId());
        assertNotNull(result.items().get(0).localIdentifier());
        assertFalse(result.items().get(0).localIdentifier().isBlank());
        assertEquals(1, result.items().get(0).attempts());
        assertEquals(NOW, result.items().get(0).startedAt());
        assertEquals(NOW, result.items().get(0).finishedAt());
        assertNotNull(result.items().get(1).localIdentifier());
        assertFalse(
                result.items().get(0).localIdentifier().equals(result.items().get(1).localIdentifier()));

        Path stateFile = stateDir.resolve("sidecar/state.json");
        assertFalse(Files.exists(stateFile));
        assertEquals(
                List.of("results", "sidecar"),
                directoryNames(stateDir));
        assertEquals(List.of("run.lock"), directoryNames(stateDir.resolve("sidecar")));
        assertEquals(List.of("batch-1.json"), directoryNames(stateDir.resolve("results")));
    }

    private static List<String> directoryNames(Path directory) {
        try (var files = Files.list(directory)) {
            return files.map(path -> path.getFileName().toString()).sorted().toList();
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    void alreadySuccessfulBatchIsSkippedIdempotently() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        writeFixture(stagingDir, "batch-1", List.of("asset-a"));
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("fake"));
        AtomicInteger calls = new AtomicInteger();
        UploadPort port = TestUploadPorts.port(
                "fake",
                assetId -> {
                    calls.incrementAndGet();
                    return UploadOutcome.uploaded("sink-1");
                },
                request -> CleanupOutcome.success(Set.of()));
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                return port;
            }
        };
        assertEquals(0, runMain(config, factory).exitCode());
        assertEquals(1, calls.get());

        Path resultFile = stateDir.resolve("results/batch-1.json");
        Path stateFile = stateDir.resolve("sidecar/state.json");
        byte[] firstResult = Files.readAllBytes(resultFile);
        byte[] firstState = Files.readAllBytes(stateFile);

        RunResult second = runMain(config, factory);

        assertEquals(0, second.exitCode(), second.err());
        assertEquals(1, calls.get());
        assertTrue(second.out().contains("Skipped: true"), second.out());
        assertArrayEquals(firstResult, Files.readAllBytes(resultFile));
        assertArrayEquals(firstState, Files.readAllBytes(stateFile));
    }

    @Test
    void discardedResultIsSkippedWithoutUploadingOrMutatingResult() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        writeFixture(stagingDir, "batch-discarded", List.of("asset-a"));
        Path resultFile = stateDir.resolve("results/batch-discarded.json");
        Files.createDirectories(resultFile.getParent());
        String discardedJson = """
                {
                  "schemaVersion": 1,
                  "batchId": "batch-discarded",
                  "status": "discarded",
                  "startedAt": "2026-12-22T12:00:00Z",
                  "finishedAt": "2026-12-22T12:05:00Z",
                  "items": []
                }
                """;
        Files.writeString(resultFile, discardedJson);
        byte[] before = Files.readAllBytes(resultFile);
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("dry-run"));
        AtomicInteger calls = new AtomicInteger();
        UploadPort failingPort = new UploadPort() {
            @Override
            public String adapterName() {
                return "failing";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                calls.incrementAndGet();
                return UploadOutcome.failed("must not be called");
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                calls.incrementAndGet();
                return CleanupOutcome.success(Set.of());
            }
        };
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                return failingPort;
            }
        };

        RunResult run = runMain(config, factory);

        assertEquals(0, run.exitCode(), run.err());
        assertEquals(0, calls.get());
        assertTrue(run.out().contains("Skipped: true"), run.out());
        assertTrue(run.out().contains("Status: discarded"), run.out());
        assertArrayEquals(before, Files.readAllBytes(resultFile));
        assertFalse(Files.exists(stateDir.resolve("sidecar/state.json")));
    }

    @Test
    void partialUploadWritesPartialResultTracksUploadsAndReturnsExitTwo() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        writeFixture(stagingDir, "batch-partial", List.of("asset-a", "asset-b", "asset-c"));
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("dry-run"));
        List<String> attempted = new ArrayList<>();
        UploadPort partialPort = new UploadPort() {
            @Override
            public String adapterName() {
                return "partial-fake";
            }

            @Override
            public UploadOutcome upload(UploadRequest request) {
                attempted.add(request.item().assetId());
                if (attempted.size() == 1) {
                    return UploadOutcome.uploaded("sink-1");
                }
                return UploadOutcome.failed("http 500");
            }

            @Override
            public CleanupOutcome cleanup(CleanupRequest request) {
                return CleanupOutcome.success(Set.of());
            }
        };
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                return partialPort;
            }
        };

        RunResult run = runMain(config, factory);

        assertEquals(2, run.exitCode(), run.err());
        assertTrue(run.out().contains("Status: partial"), run.out());
        assertEquals(List.of("asset-a", "asset-b"), attempted);

        BatchResult result = objectMapper.readValue(
                stateDir.resolve("results/batch-partial.json").toFile(), BatchResult.class);
        assertEquals(BatchStatus.PARTIAL, result.status());
        assertEquals(3, result.items().size());
        assertEquals(ItemStatus.UPLOADED, result.items().get(0).status());
        assertEquals("sink-1", result.items().get(0).sinkAssetId());
        assertEquals(ItemStatus.FAILED, result.items().get(1).status());
        assertEquals("http 500", result.items().get(1).error());
        assertNull(result.items().get(1).sinkAssetId());
        assertEquals(ItemStatus.SKIPPED, result.items().get(2).status());
        assertTrue(result.items().get(2).error().contains("not attempted"));
        assertEquals(0, result.items().get(2).attempts());

        SidecarState state = objectMapper.readValue(
                stateDir.resolve("sidecar/state.json").toFile(), SidecarState.class);
        assertEquals(BatchStatus.PARTIAL, state.lastBatchStatus());
        assertEquals(1, state.trackedAssets().size());
        assertEquals("asset-a", state.trackedAssets().get(0).assetId());
        assertEquals("sink-1", state.trackedAssets().get(0).sinkAssetId());
        assertEquals(
                result.items().get(0).localIdentifier(),
                state.trackedAssets().get(0).localIdentifier());
    }

    @Test
    void separateBatchesKeepSeparateVersionedResultFiles() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        writeFixture(stagingDir, "batch-1", List.of("asset-a"));
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("fake"));
        UploadPort port = TestUploadPorts.port(
                "fake",
                assetId -> UploadOutcome.uploaded("sink-" + assetId),
                request -> CleanupOutcome.success(Set.of()));
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                return port;
            }
        };
        assertEquals(0, runMain(config, factory).exitCode());

        writeFixture(stagingDir, "batch-2", List.of("asset-b"));
        assertEquals(0, runMain(config, factory).exitCode());

        BatchResult first = objectMapper.readValue(
                stateDir.resolve("results/batch-1.json").toFile(), BatchResult.class);
        BatchResult second = objectMapper.readValue(
                stateDir.resolve("results/batch-2.json").toFile(), BatchResult.class);
        assertEquals("batch-1", first.batchId());
        assertEquals("batch-2", second.batchId());
        assertEquals(BatchResult.CURRENT_SCHEMA_VERSION, first.schemaVersion());
        assertEquals(BatchResult.CURRENT_SCHEMA_VERSION, second.schemaVersion());

        SidecarState state = objectMapper.readValue(
                stateDir.resolve("sidecar/state.json").toFile(), SidecarState.class);
        assertEquals("batch-2", state.lastBatchId());
    }

    @Test
    void manualExportAdapterWritesPreparedJpegAndResultFileToExportDir() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        Path exportDir = tempDir.resolve("export");
        writeFixture(stagingDir, "batch-export", List.of("asset-a"));
        TestConfig config = new TestConfig(
                stagingDir, stateDir, Optional.of("manual-export"), exportDir);

        RunResult run = runMain(config, new UploadPortFactory(exportDir));

        assertEquals(0, run.exitCode(), run.err());
        assertTrue(run.out().contains("Adapter: manual-export"), run.out());
        assertTrue(run.out().contains("Status: success"), run.out());
        Path batchExportDir = exportDir.resolve("batch-export");
        assertTrue(Files.isRegularFile(batchExportDir.resolve("result.json")));
        try (var files = Files.list(batchExportDir)) {
            List<Path> jpegs = files.filter(path -> path.getFileName().toString().endsWith(".jpg"))
                    .toList();
            assertEquals(1, jpegs.size());
            assertNotNull(TestImages.decode(Files.readAllBytes(jpegs.get(0))));
        }
        BatchResult result = objectMapper.readValue(
                stateDir.resolve("results/batch-export.json").toFile(), BatchResult.class);
        assertEquals(BatchStatus.SUCCESS, result.status());
        assertEquals(ItemStatus.UPLOADED, result.items().get(0).status());
        assertNull(result.items().get(0).sinkAssetId());
        SidecarState state = objectMapper.readValue(
                stateDir.resolve("sidecar/state.json").toFile(), SidecarState.class);
        assertTrue(state.trackedAssets().isEmpty());
    }

    @Test
    void rejectsUnsupportedManifestSchemaVersion() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        String sha = stageFile(stagingDir, "batches/batch-1/asset-a.jpg", "image-bytes");
        writeRawManifest(stagingDir, manifest("batch-1", "batches/batch-1/asset-a.jpg", sha, false, 2));

        assertFatalRejection(stagingDir, stateDir, "schemaVersion");
    }

    @Test
    void rejectsManifestSha256Mismatch() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        stageFile(stagingDir, "batches/batch-1/asset-a.jpg", "image-bytes");
        writeRawManifest(
                stagingDir,
                manifest("batch-1", "batches/batch-1/asset-a.jpg", "0".repeat(64), false, 1));

        assertFatalRejection(stagingDir, stateDir, "SHA-256 mismatch");
    }

    @Test
    void rejectsManifestPathTraversalAndAbsolutePaths() throws IOException {
        for (String stagedFile : List.of("../escape.jpg", "/abs/path.jpg")) {
            Path caseDir = tempDir.resolve("case-" + Math.abs(stagedFile.hashCode()));
            Path stagingDir = caseDir.resolve("staging");
            Path stateDir = caseDir.resolve("state");
            writeRawManifest(stagingDir, manifest("batch-1", stagedFile, "deadbeef", false, 1));

            assertFatalRejection(stagingDir, stateDir, "stagedFile");
        }
    }

    @Test
    void rejectsDryRunManifest() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        String sha = stageFile(stagingDir, "batches/batch-1/asset-a.jpg", "image-bytes");
        writeRawManifest(stagingDir, manifest("batch-1", "batches/batch-1/asset-a.jpg", sha, true, 1));

        assertFatalRejection(stagingDir, stateDir, "dryRun");
    }

    @Test
    void rejectsMissingManifest() {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");

        assertFatalRejection(stagingDir, stateDir, "Manifest file does not exist");
    }

    @Test
    void rejectsUnsafeBatchIdFromManifest() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        String sha = stageFile(stagingDir, "batches/batch-1/asset-a.jpg", "image-bytes");
        writeRawManifest(stagingDir, manifest("../escape", "batches/batch-1/asset-a.jpg", sha, false, 1));

        assertFatalRejection(stagingDir, stateDir, "Unsafe batchId");
        assertFalse(Files.exists(tempDir.resolve("state/results/../escape.json")));
    }

    @Test
    void missingOrUnimplementedAdapterSelectionExitsFatalWithoutWritingOutputs() throws IOException {
        for (String adapter : List.of("aura-api")) {
            Path caseDir = tempDir.resolve("adapter-" + adapter);
            Path stagingDir = caseDir.resolve("staging");
            Path stateDir = caseDir.resolve("state");
            writeFixture(stagingDir, "batch-1", List.of("asset-a"));
            TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of(adapter));

            RunResult run = runMain(config, new UploadPortFactory(config));

            assertEquals(1, run.exitCode(), run.err());
            assertTrue(run.err().contains(adapter), run.err());
            assertTrue(run.err().contains("AURA_FRAME_ID"), run.err());
            assertFalse(Files.exists(stateDir.resolve("sidecar/state.json")));
            assertFalse(Files.exists(stateDir.resolve("results/batch-1.json")));
        }

        Path missingStaging = tempDir.resolve("missing/staging");
        Path missingState = tempDir.resolve("missing/state");
        writeFixture(missingStaging, "batch-1", List.of("asset-a"));
        RunResult missing = runMain(
                new TestConfig(missingStaging, missingState, Optional.empty()),
                new UploadPortFactory());

        assertEquals(1, missing.exitCode(), missing.err());
        assertTrue(missing.err().contains("configured explicitly"), missing.err());
        assertFalse(Files.exists(missingState.resolve("sidecar/state.json")));
        assertFalse(Files.exists(missingState.resolve("results/batch-1.json")));
    }

    @Test
    void unexpectedArgumentExitsFatalWithUsage() throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        writeFixture(stagingDir, "batch-1", List.of("asset-a"));
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("dry-run"));

        RunResult run = runMain(
                config,
                new UploadPortFactory(),
                new ManifestReader(objectMapper),
                "--unexpected",
                "value");

        assertEquals(1, run.exitCode());
        assertTrue(run.err().contains("Unknown argument: --unexpected value"), run.err());
        assertTrue(run.err().contains("Usage: aura-sync-sidecar"), run.err());
        assertFalse(Files.exists(stateDir.resolve("sidecar/run.lock")));
    }

    @Test
    void adapterCreationFailureWithNullMessagePrintsExceptionTypeCauseChainAndRedactsSecrets()
            throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        Path exportDir = tempDir.resolve("export");
        writeFixture(stagingDir, "batch-1", List.of("asset-a"));
        SidecarConfig config = TestSidecarConfigs.aura(
                stagingDir,
                stateDir,
                exportDir,
                "frame-1",
                "frame-1",
                "user-1",
                "token-secret",
                false,
                "operator@example.test",
                "pw-secret-123",
                null);
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                throw new IllegalStateException(
                        null,
                        new IllegalArgumentException(
                                "config failed for token-secret and pw-secret-123"));
            }
        };

        RunResult run = runMain(config, factory);

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("Sidecar configuration error:"), run.err());
        assertTrue(run.err().contains("java.lang.IllegalStateException"), run.err());
        assertTrue(run.err().contains("caused by:"), run.err());
        assertTrue(run.err().contains("java.lang.IllegalArgumentException"), run.err());
        assertTrue(run.err().contains("***REDACTED***"), run.err());
        assertFalse(run.err().contains("token-secret"), run.err());
        assertFalse(run.err().contains("pw-secret-123"), run.err());
        assertFalse(Files.exists(stateDir.resolve("sidecar/state.json")));
    }

    @Test
    void serviceFailureWithNullMessagePrintsExceptionTypeAndCauseChainAndReleasesLock()
            throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        Path exportDir = tempDir.resolve("export");
        writeFixture(stagingDir, "batch-1", List.of("asset-a"));
        SidecarConfig config = TestSidecarConfigs.aura(
                stagingDir,
                stateDir,
                exportDir,
                "frame-1",
                "frame-1",
                "user-1",
                "token-secret",
                false,
                "operator@example.test",
                "pw-secret-123",
                null);
        ManifestReader throwingReader = new ManifestReader() {
            @Override
            public Manifest readAndValidate(Path ignored) {
                throw new IllegalStateException(
                        null, new RuntimeException("service failed token-secret"));
            }
        };
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                return new dev.schaefer.immich.sidecar.adapters.upload.DryRunUploadAdapter();
            }
        };
        RunResult run = runMain(config, factory, throwingReader);

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains("Sidecar run failed:"), run.err());
        assertTrue(run.err().contains("java.lang.IllegalStateException"), run.err());
        assertTrue(run.err().contains("caused by:"), run.err());
        assertTrue(run.err().contains("java.lang.RuntimeException"), run.err());
        assertTrue(run.err().contains("***REDACTED***"), run.err());
        assertFalse(run.err().contains("token-secret"), run.err());
        assertFalse(run.err().contains("null"), run.err());

        Path lockFile = stateDir.resolve("sidecar/run.lock");
        try (FileChannel channel = FileChannel.open(
                        lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = channel.tryLock()) {
            assertNotNull(lock, "sidecar run lock must be released after failure");
        }
    }

    @Test
    void overlappingRunLockFailsClearlyWithoutMutatingStateOrResultsAndReleasesAfterRun()
            throws IOException {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        writeFixture(stagingDir, "batch-1", List.of("asset-a"));
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("fake"));
        Path lockFile = stateDir.resolve("sidecar/run.lock");
        Files.createDirectories(lockFile.getParent());
        UploadPort port = TestUploadPorts.port(
                "fake",
                assetId -> UploadOutcome.uploaded("sink-1"),
                request -> CleanupOutcome.success(Set.of()));
        UploadPortFactory factory = new UploadPortFactory() {
            @Override
            public UploadPort create(Optional<String> configuredAdapter) {
                return port;
            }
        };

        try (FileChannel channel = FileChannel.open(
                        lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock heldLock = channel.tryLock()) {
            assertNotNull(heldLock);
            RunResult blocked = runMain(config, factory);

            assertEquals(1, blocked.exitCode(), blocked.err());
            assertTrue(blocked.err().contains("Another sidecar run is already in progress"), blocked.err());
            assertFalse(Files.exists(stateDir.resolve("sidecar/state.json")));
            assertFalse(Files.exists(stateDir.resolve("results/batch-1.json")));
        }

        RunResult completed = runMain(config, factory);

        assertEquals(0, completed.exitCode(), completed.err());
        assertTrue(Files.exists(stateDir.resolve("sidecar/state.json")));
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock lock = channel.tryLock()) {
            assertNotNull(lock, "sidecar run lock must be released after a normal run");
        }
    }

    @Test
    void crossProcessHeldRunLockIsRejectedWithoutMutatingStateOrResults() throws Exception {
        Path stagingDir = tempDir.resolve("staging");
        Path stateDir = tempDir.resolve("state");
        writeFixture(stagingDir, "batch-1", List.of("asset-a"));
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("dry-run"));
        Path lockFile = stateDir.resolve("sidecar/run.lock");
        Files.createDirectories(lockFile.getParent());
        String javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process holder = new ProcessBuilder(
                        javaExecutable,
                        "-cp",
                        System.getProperty("java.class.path"),
                        SidecarRunLockHolder.class.getName(),
                        lockFile.toString())
                .redirectErrorStream(true)
                .start();
        try {
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(holder.getInputStream(), StandardCharsets.UTF_8));
            assertEquals("LOCKED", reader.readLine());
            RunResult blocked = runMain(config, new UploadPortFactory());
            assertEquals(1, blocked.exitCode(), blocked.err());
            assertTrue(blocked.err().contains("Another sidecar run is already in progress"), blocked.err());
            assertFalse(Files.exists(stateDir.resolve("sidecar/state.json")));
            assertFalse(Files.exists(stateDir.resolve("results/batch-1.json")));
        } finally {
            holder.getOutputStream().close();
            holder.destroy();
            if (!holder.waitFor(5, TimeUnit.SECONDS)) {
                holder.destroyForcibly();
                holder.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private void assertFatalRejection(Path stagingDir, Path stateDir, String expectedError) {
        TestConfig config = new TestConfig(stagingDir, stateDir, Optional.of("dry-run"));

        RunResult run = runMain(config, new UploadPortFactory());

        assertEquals(1, run.exitCode(), run.err());
        assertTrue(run.err().contains(expectedError), run.err());
        assertFalse(Files.exists(stateDir.resolve("sidecar/state.json")));
        if (Files.isDirectory(stateDir.resolve("results"))) {
            try (var files = Files.list(stateDir.resolve("results"))) {
                assertEquals(0, files.count());
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
        }
    }

    private String stageFile(Path stagingDir, String stagedFile, String content) throws IOException {
        Path stagedPath = stagingDir.resolve(stagedFile);
        Files.createDirectories(stagedPath.getParent());
        Files.writeString(stagedPath, content);
        return ManifestWriter.sha256Hex(stagedPath);
    }

    private void writeRawManifest(Path stagingDir, Manifest manifest) throws IOException {
        Files.createDirectories(stagingDir);
        objectMapper
                .writerWithDefaultPrettyPrinter()
                .writeValue(stagingDir.resolve("manifest.json").toFile(), manifest);
    }

    private static Manifest manifest(
            String batchId, String stagedFile, String sha256, boolean dryRun, int schemaVersion) {
        return new Manifest(
                schemaVersion,
                batchId,
                GENERATED_AT,
                Manifest.SINK_ID,
                dryRun,
                new ManifestWindow(REFERENCE_DATE, 14, 14),
                CleanupPolicy.REPLACE_TRACKED,
                List.of(new ManifestItem(
                        "asset-a",
                        "asset-a.jpg",
                        stagedFile,
                        sha256,
                        CAPTURED_AT,
                        CAPTURE_DATE,
                        4000,
                        3000)));
    }

    private RunResult runMain(SidecarConfig config, UploadPortFactory factory) {
        return runMain(config, factory, new ManifestReader(objectMapper));
    }

    private RunResult runMain(
            SidecarConfig config, UploadPortFactory factory, ManifestReader manifestReader) {
        return runMain(config, factory, manifestReader, new String[0]);
    }

    private RunResult runMain(
            SidecarConfig config,
            UploadPortFactory factory,
            ManifestReader manifestReader,
            String... args) {
        JsonSidecarStateStore stateStore = new JsonSidecarStateStore(config.stateDir());
        FileBatchResultStore resultStore = new FileBatchResultStore(config.stateDir());
        SidecarService service = new SidecarService(
                manifestReader,
                stateStore,
                resultStore,
                Clock.fixed(NOW, ZoneOffset.UTC),
                new SidecarRunSettings(0, 3, List.of(0L, 0L, 0L), 1.0),
                millis -> { });
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        SidecarMain main = new SidecarMain(
                config,
                service,
                factory,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        int exitCode = main.run(args);

        return new RunResult(
                exitCode,
                out.toString(StandardCharsets.UTF_8),
                err.toString(StandardCharsets.UTF_8));
    }

    private Manifest writeFixture(Path stagingDir, String batchId, List<String> assetIds) throws IOException {
        return writeFixture(stagingDir, batchId, assetIds, TestImages.png(40, 30), 40, 30);
    }

    private Manifest writeFixture(
            Path stagingDir, String batchId, List<String> assetIds, byte[] imageBytes, int width, int height)
            throws IOException {
        ManifestWriter writer = new ManifestWriter(objectMapper);
        List<ManifestItem> items = assetIds.stream()
                .map(assetId -> {
                    String stagedFile = "batches/" + batchId + "/" + assetId + ".jpg";
                    Path stagedPath = stagingDir.resolve(stagedFile);
                    try {
                        Files.createDirectories(stagedPath.getParent());
                        Files.write(stagedPath, imageBytes);
                        String sha256 = ManifestWriter.sha256Hex(stagedPath);
                        return new ManifestItem(
                                assetId,
                                assetId + ".jpg",
                                stagedFile,
                                sha256,
                                CAPTURED_AT,
                                CAPTURE_DATE,
                                width,
                                height);
                    } catch (IOException failure) {
                        throw new IllegalStateException(failure);
                    }
                })
                .toList();
        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                batchId,
                GENERATED_AT,
                Manifest.SINK_ID,
                false,
                new ManifestWindow(REFERENCE_DATE, 14, 14),
                CleanupPolicy.REPLACE_TRACKED,
                items);
        writer.write(stagingDir, manifest);
        return manifest;
    }

    private record RunResult(int exitCode, String out, String err) {
    }

    private record TestConfig(
            Path stagingDir, Path stateDir, Optional<String> adapter, Path exportDir)
            implements SidecarConfig {

        TestConfig(Path stagingDir, Path stateDir, Optional<String> adapter) {
            this(stagingDir, stateDir, adapter, Path.of("/export"));
        }

        @Override
        public SidecarConfig.Upload upload() {
            return new SidecarConfig.Upload() {
                @Override
                public long delayBetweenAssetsMs() {
                    return 0;
                }

                @Override
                public int maxAttempts() {
                    return 3;
                }

                @Override
                public String retryBackoffMs() {
                    return "0,0,0";
                }
            };
        }

        @Override
        public SidecarConfig.Cleanup cleanup() {
            return () -> 1.0;
        }

        @Override
        public SidecarConfig.Presentation presentation() {
            return new SidecarConfig.Presentation() {
                @Override
                public String landscape() {
                    return "crop";
                }

                @Override
                public String portrait() {
                    return "fit";
                }
            };
        }

        @Override
        public SidecarConfig.Aura aura() {
            return new SidecarConfig.Aura() {
                @Override
                public String apiBaseUrl() {
                    return "https://api.pushd.com/v5";
                }

                @Override
                public Optional<String> userId() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> authToken() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> frameId() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> frameAllowlist() {
                    return Optional.empty();
                }

                @Override
                public Optional<String> tokenCacheFile() {
                    return Optional.empty();
                }

                @Override
                public String cognitoRegion() {
                    return "us-east-1";
                }

                @Override
                public String cognitoIdentityPoolId() {
                    return "us-east-1:b92826c0-8274-43db-abff-136977c13598";
                }

                @Override
                public String s3Bucket() {
                    return "images.senseapp.co";
                }

                @Override
                public SidecarConfig.Aura.Login login() {
                    return new SidecarConfig.Aura.Login() {
                        @Override
                        public boolean enabled() {
                            return false;
                        }

                        @Override
                        public Optional<String> email() {
                            return Optional.empty();
                        }

                        @Override
                        public Optional<String> password() {
                            return Optional.empty();
                        }
                    };
                }
            };
        }
    }
}
