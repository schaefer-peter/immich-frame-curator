package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.ManifestReader;
import dev.schaefer.immich.sidecar.adapters.upload.ManualExportUploadAdapter;
import dev.schaefer.immich.sidecar.adapters.upload.UploadPortFactory;
import dev.schaefer.immich.sidecar.application.SidecarService;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;

@QuarkusTest
class SidecarQuarkusWiringTest {

    @Inject
    SidecarConfig config;

    @Inject
    SidecarService sidecarService;

    @Inject
    ManifestReader manifestReader;

    @Inject
    UploadPortFactory uploadPortFactory;

    @Inject
    SidecarMain sidecarMain;

    @Test
    void wiresSidecarBeansAndDefaults() {
        assertNotNull(sidecarService);
        assertNotNull(manifestReader);
        assertNotNull(uploadPortFactory);
        assertNotNull(sidecarMain);
        assertEquals(Path.of("/staging"), config.stagingDir());
        assertEquals(Path.of("/state"), config.stateDir());
        assertEquals(Path.of("/export"), config.exportDir());
        assertTrue(config.adapter().map(String::isBlank).orElse(true));
        assertInstanceOf(
                ManualExportUploadAdapter.class,
                uploadPortFactory.create(Optional.of("manual-export")));
    }
}
