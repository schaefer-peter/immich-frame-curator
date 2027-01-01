package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraApiConfig;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuraApiConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void fromConfigResolvesCommaSeparatedAllowlistAndDefaultTokenCachePath() {
        Path stateDir = tempDir.resolve("state");
        Path exportDir = tempDir.resolve("export");
        SidecarConfig config = TestSidecarConfigs.aura(
                stateDir,
                stateDir,
                exportDir,
                "frame-2",
                " frame-1 , frame-2 , ",
                "user-1",
                "token-secret",
                false,
                null,
                null,
                null);

        AuraApiConfig resolved = AuraApiConfig.from(config);

        assertEquals(Set.of("frame-1", "frame-2"), resolved.allowedFrameIds());
        assertEquals("frame-2", resolved.frameId());
        assertEquals(stateDir.toAbsolutePath().normalize().resolve("aura-token.json"), resolved.tokenCacheFile());
        assertEquals("https://api.pushd.com/v5", resolved.apiBaseUrl());
        assertFalse(resolved.loginEnabled());
    }

    @Test
    void fromConfigHonorsTokenCacheFileOverrideAndLoginSettings() {
        Path stateDir = tempDir.resolve("state");
        Path customCache = tempDir.resolve("custom/aura-session.json");
        SidecarConfig config = TestSidecarConfigs.aura(
                stateDir,
                stateDir,
                tempDir.resolve("export"),
                "frame-1",
                "frame-1",
                null,
                null,
                true,
                "operator@example.test",
                "pw-secret",
                customCache.toString());

        AuraApiConfig resolved = AuraApiConfig.from(config);

        assertEquals(customCache, resolved.tokenCacheFile());
        assertTrue(resolved.loginEnabled());
        assertEquals("operator@example.test", resolved.email());
        assertEquals("pw-secret", resolved.password());
        assertFalse(resolved.toString().contains("pw-secret"));
    }

    @Test
    void fromConfigRejectsMissingAllowlistOrUnlistedFrame() {
        SidecarConfig missingAllowlist = TestSidecarConfigs.aura(
                tempDir.resolve("state"),
                tempDir.resolve("state"),
                tempDir.resolve("export"),
                "frame-1",
                " ",
                "user-1",
                "token-secret",
                false,
                null,
                null,
                null);
        SidecarConfig unlistedFrame = TestSidecarConfigs.aura(
                tempDir.resolve("state"),
                tempDir.resolve("state"),
                tempDir.resolve("export"),
                "frame-1",
                "frame-2",
                "user-1",
                "token-secret",
                false,
                null,
                null,
                null);

        IllegalArgumentException missingFailure =
                assertThrows(IllegalArgumentException.class, () -> AuraApiConfig.from(missingAllowlist));
        IllegalArgumentException unlistedFailure =
                assertThrows(IllegalArgumentException.class, () -> AuraApiConfig.from(unlistedFrame));

        assertTrue(missingFailure.getMessage().contains("AURA_FRAME_ALLOWLIST"), missingFailure.getMessage());
        assertTrue(unlistedFailure.getMessage().contains("allowlist"), unlistedFailure.getMessage());
    }
}
