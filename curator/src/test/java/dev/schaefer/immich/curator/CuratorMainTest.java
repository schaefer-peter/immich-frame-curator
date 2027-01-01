package dev.schaefer.immich.curator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.adapters.sink.LocalStagingSink;
import dev.schaefer.immich.curator.adapters.state.JsonFileStateStore;
import dev.schaefer.immich.curator.application.CooldownFilter;
import dev.schaefer.immich.curator.application.SeasonalCuratorService;
import dev.schaefer.immich.curator.application.SeriesDeduplicator;
import dev.schaefer.immich.curator.application.TimeWindowScorer;
import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.config.ImmichConfig;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class CuratorMainTest {

    private static final String API_KEY = "super-secret-api-key";
    private static final String BASE_URL = "http://immich.test:2283";
    private static final Instant NOW = Instant.parse("2026-12-22T12:00:00Z");

    @TempDir
    Path tempDir;

    @Test
    void unknownCliFlagsFailLoudly() {
        TestConfig config = new TestConfig(tempDir, true);

        MainRun run = runMain(config, "--bogus");

        assertEquals(1, run.exitCode());
        assertTrue(run.err().contains("Unknown argument: --bogus"));
        assertTrue(run.err().contains("Usage:"));
        assertFalse(Files.exists(config.stateFile()));
        assertFalse(Files.exists(config.stagingDir()));
    }

    @Test
    void respectsDryRunTrueByDefaultAndWithFlag() {
        TestConfig defaultConfig = new TestConfig(tempDir.resolve("default"), true);

        MainRun defaultRun = runMain(defaultConfig);

        assertEquals(0, defaultRun.exitCode());
        assertTrue(defaultRun.out().contains("Dry run: true"));
        assertTrue(defaultRun.out().contains("Immich base URL: " + BASE_URL));
        assertTrue(defaultRun.out().contains("Fetched candidates: 1"));
        assertTrue(defaultRun.out().contains("Selected batch items: 1"));
        assertTrue(defaultRun.out().contains("2026-12-22"));
        assertTrue(defaultRun.out().contains("asset-a"));
        assertTrue(defaultRun.out().contains("winter.jpg"));
        assertFalse(defaultRun.out().contains(API_KEY));
        assertFalse(defaultRun.err().contains(API_KEY));
        assertFalse(Files.exists(defaultConfig.stateFile()));
        assertFalse(Files.exists(defaultConfig.stagingDir()));

        TestConfig liveConfig = new TestConfig(tempDir.resolve("forced-dry"), false);

        MainRun forcedDryRun = runMain(liveConfig, "--dry-run");

        assertEquals(0, forcedDryRun.exitCode());
        assertTrue(forcedDryRun.out().contains("Dry run: true"));
        assertFalse(Files.exists(liveConfig.stateFile()));
        assertFalse(Files.exists(liveConfig.stagingDir()));
    }

    @Test
    void openBatchReturnsExitCodeThreeAndDiscardFlagCreatesNewBatch() throws IOException {
        TestConfig config = new TestConfig(tempDir, false);
        Clock dayOne = Clock.fixed(NOW, ZoneOffset.UTC);
        Clock dayTwo = Clock.fixed(NOW.plus(Duration.ofDays(1)), ZoneOffset.UTC);

        MainRun first = runMainAt(config, dayOne);
        assertEquals(0, first.exitCode());
        Path manifestFile = config.stagingDir().resolve("manifest.json");
        String firstManifest = Files.readString(manifestFile);
        JsonFileStateStore store = new JsonFileStateStore(config.stateFile(), new ObjectMapper());
        String firstBatchId = store.load().pendingUploads().get(0).batchId();

        MainRun blocked = runMainAt(config, dayTwo);
        assertEquals(3, blocked.exitCode());
        assertTrue(blocked.out().contains("Open batch: " + firstBatchId));
        assertEquals(firstManifest, Files.readString(manifestFile));

        MainRun discarded = runMainAt(config, dayTwo, "--discard-open-batch");
        assertEquals(0, discarded.exitCode());
        assertNotEquals(firstManifest, Files.readString(manifestFile));
        assertTrue(store.load().discardedBatchIds().contains(firstBatchId));
    }

    private MainRun runMain(TestConfig config, String... args) {
        return runMainAt(config, Clock.fixed(NOW, ZoneOffset.UTC), args);
    }

    private MainRun runMainAt(TestConfig config, Clock clock, String... args) {
        ObjectMapper objectMapper = new ObjectMapper();
        JsonFileStateStore stateStore = new JsonFileStateStore(config.stateFile(), objectMapper);
        ImmichAssetSource source = new ImmichAssetSource() {
            @Override
            public List<ImmichAsset> fetchAssets() {
                return List.of(new ImmichAsset(
                        "asset-a",
                        "IMAGE",
                        "winter.jpg",
                        Instant.parse("2026-12-22T10:00:00Z"),
                        false,
                        false,
                        false,
                        4000,
                        3000,
                        LocalDateTime.of(2026, 12, 22, 23, 30)));
            }

            @Override
            public Optional<byte[]> downloadOriginal(String assetId) {
                return Optional.of(("image-" + assetId).getBytes(StandardCharsets.UTF_8));
            }
        };
        LocalStagingSink sink = new LocalStagingSink(config.stagingDir(), objectMapper, source);
        TimeWindowScorer scorer = (candidates, now) ->
                candidates.stream().map(asset -> new ScoredAsset(asset, 1.0)).toList();
        SeasonalCuratorService service = new SeasonalCuratorService(
                source,
                scorer,
                new SeriesDeduplicator(10, 1),
                new CooldownFilter(30),
                stateStore,
                sink,
                10,
                ZoneOffset.UTC,
                3,
                10,
                14,
                clock,
                config.stagingDir(),
                config.root.resolve("state/results"),
                1);
        ImmichConfig immichConfig = new ImmichConfig() {
            @Override
            public String baseUrl() {
                return BASE_URL;
            }

            @Override
            public Optional<String> apiKey() {
                return Optional.of(API_KEY);
            }
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        CuratorMain main = new CuratorMain(
                service,
                config,
                immichConfig,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        int exitCode = main.run(args);

        return new MainRun(
                exitCode,
                out.toString(StandardCharsets.UTF_8),
                err.toString(StandardCharsets.UTF_8));
    }

    private record MainRun(int exitCode, String out, String err) {
    }

    private static final class TestConfig implements CuratorConfig {

        private final Path root;
        private final boolean dryRun;

        private TestConfig(Path root, boolean dryRun) {
            this.root = root;
            this.dryRun = dryRun;
        }

        @Override
        public Path stagingDir() {
            return root.resolve("staging");
        }

        @Override
        public boolean dryRun() {
            return dryRun;
        }

        @Override
        public Path stateFile() {
            return root.resolve("data/state.json");
        }

        @Override
        public String timezone() {
            return "UTC";
        }

        @Override
        public int cooldownDays() {
            return 30;
        }

        @Override
        public int dedupWindowMinutes() {
            return 10;
        }

        @Override
        public int maxPerSeries() {
            return 1;
        }

        @Override
        public int windowDays() {
            return 14;
        }

        @Override
        public int batchSize() {
            return 10;
        }

        @Override
        public int maxPerDay() {
            return 3;
        }

        @Override
        public int maxPerYear() {
            return 10;
        }

        @Override
        public boolean includeFavoritesOnly() {
            return false;
        }

        @Override
        public boolean excludeVideos() {
            return true;
        }

        @Override
        public boolean excludeScreenshots() {
            return true;
        }

        @Override
        public List<String> excludedExtensions() {
            return List.of("nef", "cr2", "cr3", "arw", "dng", "rw2", "orf", "raf", "pef", "srw");
        }

        @Override
        public Optional<Integer> minWidth() {
            return Optional.empty();
        }

        @Override
        public Optional<Integer> minHeight() {
            return Optional.empty();
        }

        @Override
        public int preferredWidth() {
            return 1600;
        }

        @Override
        public int preferredHeight() {
            return 1200;
        }

        @Override
        public String cleanupPolicy() {
            return "replace-tracked";
        }
    }
}
