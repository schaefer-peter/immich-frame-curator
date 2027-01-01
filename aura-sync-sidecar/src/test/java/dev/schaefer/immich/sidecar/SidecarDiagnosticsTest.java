package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.sidecar.config.SecretRedactor;
import org.junit.jupiter.api.Test;

class SidecarDiagnosticsTest {

    @Test
    void debugStackTraceIncludesCauseChainAndRedactsSecrets() {
        SecretRedactor redactor = SecretRedactor.of("token-secret", "pw-secret");
        IllegalStateException failure = new IllegalStateException(
                "failed with token-secret",
                new RuntimeException("nested pw-secret"));

        String trace = SidecarMain.formatStackTrace(failure, redactor);

        assertTrue(trace.contains("java.lang.IllegalStateException"), trace);
        assertTrue(trace.contains("java.lang.RuntimeException"), trace);
        assertTrue(trace.contains("Caused by:"), trace);
        assertFalse(trace.contains("token-secret"), trace);
        assertFalse(trace.contains("pw-secret"), trace);
        assertTrue(trace.contains(SecretRedactor.REDACTED), trace);
    }
}
