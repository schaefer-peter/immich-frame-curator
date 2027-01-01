package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
        assertEquals(2000, config.upload().delayBetweenAssetsMs());
        assertEquals(3, config.upload().maxAttempts());
        assertEquals("2000,4000,8000", config.upload().retryBackoffMs());
        assertEquals(1.0, config.cleanup().minSuccessRatio());
        assertEquals("crop", config.presentation().landscape());
        assertEquals("fit", config.presentation().portrait());
        assertEquals("https://api.pushd.com/v5", config.aura().apiBaseUrl());
        assertEquals("us-east-1", config.aura().cognitoRegion());
        assertEquals(
                "us-east-1:b92826c0-8274-43db-abff-136977c13598",
                config.aura().cognitoIdentityPoolId());
        assertEquals("images.senseapp.co", config.aura().s3Bucket());
        assertFalse(config.aura().login().enabled());
        assertTrue(config.aura().frameId().map(String::isBlank).orElse(true));
        assertTrue(config.aura().frameAllowlist().map(String::isBlank).orElse(true));
        assertTrue(config.aura().userId().map(String::isBlank).orElse(true));
        assertTrue(config.aura().authToken().map(String::isBlank).orElse(true));
        assertTrue(config.aura().tokenCacheFile().map(String::isBlank).orElse(true));
        assertTrue(config.aura().login().email().map(String::isBlank).orElse(true));
        assertTrue(config.aura().login().password().map(String::isBlank).orElse(true));
        assertInstanceOf(
                ManualExportUploadAdapter.class,
                uploadPortFactory.create(Optional.of("manual-export")));

        IllegalArgumentException auraFailure = assertThrows(
                IllegalArgumentException.class,
                () -> uploadPortFactory.create(Optional.of("aura-api")));
        assertTrue(auraFailure.getMessage().contains("AURA_FRAME_ID"), auraFailure.getMessage());
        assertTrue(auraFailure.getMessage().contains("no fallback"), auraFailure.getMessage());
    }
}
