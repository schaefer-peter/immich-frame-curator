package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.sidecar.adapters.upload.AuraApiUploadAdapter;
import dev.schaefer.immich.sidecar.adapters.upload.DryRunUploadAdapter;
import dev.schaefer.immich.sidecar.adapters.upload.ManualExportUploadAdapter;
import dev.schaefer.immich.sidecar.adapters.upload.UploadPortFactory;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UploadPortFactoryTest {

    private final UploadPortFactory factory = new UploadPortFactory();

    @TempDir
    Path tempDir;

    @Test
    void manualExportSelectionReturnsManualExportAdapterForConfiguredDirectory() {
        Path exportDir = tempDir.resolve("export");
        UploadPort port = new UploadPortFactory(exportDir).create(Optional.of("manual-export"));

        assertInstanceOf(ManualExportUploadAdapter.class, port);
        assertEquals("manual-export", port.adapterName());
    }

    @Test
    void dryRunSelectionReturnsDryRunAdapter() {
        UploadPort port = factory.create(Optional.of("dry-run"));

        assertInstanceOf(DryRunUploadAdapter.class, port);
        assertEquals("dry-run", port.adapterName());
    }

    @Test
    void missingOrBlankSelectionFailsExplicitly() {
        for (Optional<String> selection
                : List.<Optional<String>>of(Optional.empty(), Optional.of(""), Optional.of("   "))) {
            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class, () -> factory.create(selection));

            assertTrue(failure.getMessage().contains("configured explicitly"), failure.getMessage());
            assertTrue(failure.getMessage().contains("SIDECAR_ADAPTER"), failure.getMessage());
            assertTrue(failure.getMessage().contains("aura-api"), failure.getMessage());
            assertTrue(failure.getMessage().contains("manual-export"), failure.getMessage());
            assertTrue(failure.getMessage().contains("dry-run"), failure.getMessage());
        }
    }

    @Test
    void auraApiSelectionReturnsAuraApiAdapterWhenConfigured() {
        SidecarConfig config = TestSidecarConfigs.validAura(
                tempDir.resolve("state"), tempDir.resolve("export"), "frame-1", "frame-1,frame-2");

        UploadPort port = new UploadPortFactory(config).create(Optional.of("aura-api"));

        assertInstanceOf(AuraApiUploadAdapter.class, port);
        assertEquals("aura-api", port.adapterName());
    }

    @Test
    void auraApiWithoutConfigurationFailsClearlyWithoutFallback() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class, () -> factory.create(Optional.of("aura-api")));

        assertTrue(failure.getMessage().contains("aura-api"), failure.getMessage());
        assertTrue(failure.getMessage().contains("configuration"), failure.getMessage());
        assertTrue(failure.getMessage().contains("no fallback"), failure.getMessage());
    }

    @Test
    void auraApiWithUnsafeFrameConfigurationFailsClearlyWithoutFallback() {
        SidecarConfig config = TestSidecarConfigs.validAura(
                tempDir.resolve("state"), tempDir.resolve("export"), "frame-1", "other-frame");

        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> new UploadPortFactory(config).create(Optional.of("aura-api")));

        assertTrue(failure.getMessage().contains("allowlist"), failure.getMessage());
        assertTrue(failure.getMessage().contains("no fallback"), failure.getMessage());
    }

    @Test
    void auraApiWithInvalidPresentationConfigurationFailsClearlyWithoutFallback() {
        SidecarConfig base = TestSidecarConfigs.validAura(
                tempDir.resolve("state"), tempDir.resolve("export"), "frame-1", "frame-1");
        SidecarConfig config = TestSidecarConfigs.withPresentation(base, "stretch", "fit");

        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class,
                () -> new UploadPortFactory(config).create(Optional.of("aura-api")));

        assertTrue(failure.getMessage().contains("sidecar.presentation.landscape"),
                failure.getMessage());
        assertTrue(failure.getMessage().contains("crop"), failure.getMessage());
        assertTrue(failure.getMessage().contains("fit"), failure.getMessage());
        assertTrue(failure.getMessage().contains("no fallback"), failure.getMessage());
    }

    @Test
    void unknownAdapterIsRejected() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class, () -> factory.create(Optional.of("bogus")));

        assertTrue(failure.getMessage().contains("Unsupported upload adapter 'bogus'"), failure.getMessage());
        assertTrue(failure.getMessage().contains("dry-run"), failure.getMessage());
    }
}
