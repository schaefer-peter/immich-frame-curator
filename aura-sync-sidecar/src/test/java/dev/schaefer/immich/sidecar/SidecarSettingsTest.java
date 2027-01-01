package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.sidecar.adapters.state.FileBatchResultStore;
import dev.schaefer.immich.sidecar.adapters.state.JsonSidecarStateStore;
import dev.schaefer.immich.sidecar.adapters.upload.UploadPortFactory;
import dev.schaefer.immich.sidecar.application.ImagePreparer;
import dev.schaefer.immich.sidecar.application.SidecarRunSettings;
import dev.schaefer.immich.sidecar.application.SidecarService;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SidecarSettingsTest {

    @TempDir
    Path tempDir;

    @Test
    void defaultsMatchSpecifiedRetryAndCleanupValues() {
        SidecarRunSettings settings = SidecarRunSettings.defaults();

        assertEquals(2000, settings.delayBetweenAssetsMs());
        assertEquals(3, settings.maxAttempts());
        assertEquals(List.of(2000L, 4000L, 8000L), settings.retryBackoffMs());
        assertEquals(1.0, settings.minSuccessRatio());
        assertEquals(2000, settings.backoffMillisForRetry(1));
        assertEquals(4000, settings.backoffMillisForRetry(2));
        assertEquals(8000, settings.backoffMillisForRetry(3));
        assertEquals(8000, settings.backoffMillisForRetry(4));
    }

    @Test
    void parsesConfiguredValuesFromSidecarConfig() {
        SidecarConfig delegate = TestSidecarConfigs.validAura(
                tempDir.resolve("state"), tempDir.resolve("export"), "frame-1", "frame-1");
        SidecarConfig config = TestSidecarConfigs.withRunSettings(
                delegate, 1500, 4, " 100, 200,300 ", 0.75);

        SidecarRunSettings settings = SidecarRunSettings.from(config);

        assertEquals(1500, settings.delayBetweenAssetsMs());
        assertEquals(4, settings.maxAttempts());
        assertEquals(List.of(100L, 200L, 300L), settings.retryBackoffMs());
        assertEquals(0.75, settings.minSuccessRatio());
    }

    @Test
    void rejectsInvalidRatioDelaysAttemptsAndBackoffValues() {
        IllegalArgumentException belowRange = assertThrows(
                IllegalArgumentException.class,
                () -> new SidecarRunSettings(0, 1, List.of(), -0.01));
        assertTrue(belowRange.getMessage().contains("min-success-ratio"));
        IllegalArgumentException aboveRange = assertThrows(
                IllegalArgumentException.class,
                () -> new SidecarRunSettings(0, 1, List.of(), 1.01));
        assertTrue(aboveRange.getMessage().contains("min-success-ratio"));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SidecarRunSettings(0, 1, List.of(), Double.NaN));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SidecarRunSettings(-1, 1, List.of(), 1.0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SidecarRunSettings(0, 0, List.of(), 1.0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new SidecarRunSettings(0, 1, List.of(-1L), 1.0));

        SidecarConfig delegate = TestSidecarConfigs.validAura(
                tempDir.resolve("state"), tempDir.resolve("export"), "frame-1", "frame-1");
        SidecarConfig invalidBackoff = TestSidecarConfigs.withRunSettings(
                delegate, 0, 3, "2000,not-a-number", 1.0);
        IllegalArgumentException backoffFailure = assertThrows(
                IllegalArgumentException.class,
                () -> SidecarRunSettings.from(invalidBackoff));
        assertTrue(backoffFailure.getMessage().contains("retry-backoff-ms"));
    }

    @Test
    void invalidRatioInConfigExitsFatalWithoutWritingStateOrResults() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path stagingDir = tempDir.resolve("staging");
        SidecarTestSupport.writeManifest(stagingDir, "batch-invalid-ratio", List.of("asset-a"));
        SidecarConfig base = TestSidecarConfigs.validAura(
                stateDir, tempDir.resolve("export"), "frame-1", "frame-1");
        SidecarConfig invalidRatioConfig = TestSidecarConfigs.withRunSettings(
                base, 0, 3, "2000,4000,8000", 1.5);
        SidecarConfig configured = new SidecarConfig() {
            @Override
            public Path stagingDir() {
                return stagingDir;
            }

            @Override
            public Path stateDir() {
                return stateDir;
            }

            @Override
            public Path exportDir() {
                return invalidRatioConfig.exportDir();
            }

            @Override
            public Optional<String> adapter() {
                return Optional.of("dry-run");
            }

            @Override
            public SidecarConfig.Upload upload() {
                return invalidRatioConfig.upload();
            }

            @Override
            public SidecarConfig.Cleanup cleanup() {
                return invalidRatioConfig.cleanup();
            }

            @Override
            public SidecarConfig.Presentation presentation() {
                return invalidRatioConfig.presentation();
            }

            @Override
            public SidecarConfig.Aura aura() {
                return invalidRatioConfig.aura();
            }
        };
        SidecarService service = new SidecarService(
                new ManifestReader(),
                new JsonSidecarStateStore(stateDir),
                new FileBatchResultStore(stateDir),
                Clock.fixed(SidecarTestSupport.NOW, ZoneOffset.UTC),
                new ImagePreparer(),
                configured,
                millis -> { });
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        SidecarMain main = new SidecarMain(
                configured,
                service,
                new UploadPortFactory(),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

        int exitCode = main.run();

        assertEquals(1, exitCode);
        assertTrue(err.toString(StandardCharsets.UTF_8).contains("min-success-ratio"),
                err.toString(StandardCharsets.UTF_8));
        assertFalse(Files.exists(stateDir.resolve("sidecar-state.json")));
        assertFalse(Files.exists(stateDir.resolve("results/batch-invalid-ratio.json")));
    }
}
