package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.sidecar.config.SecretRedactor;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SecretRedactorTest {

    @Test
    void redactsLongestSecretsFirstAndIgnoresNullAndBlankValues() {
        SecretRedactor redactor =
                SecretRedactor.of(Arrays.asList("token", "token-secret", null, " ", "user-1"));

        assertEquals(
                "***REDACTED*** and ***REDACTED*** and ***REDACTED***",
                redactor.redact("token-secret and token and user-1"));
        assertNull(redactor.redact(null));
        assertTrue(SecretRedactor.of((String[]) null).redact("nothing").contains("nothing"));
    }
}
