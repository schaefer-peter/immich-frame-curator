package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.sidecar.adapters.upload.DryRunUploadAdapter;
import dev.schaefer.immich.sidecar.adapters.upload.UploadPortFactory;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class UploadPortFactoryTest {

    private final UploadPortFactory factory = new UploadPortFactory();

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
    void unimplementedAdaptersFailClearlyWithoutFallback() {
        for (String adapter : List.of("aura-api", "manual-export")) {
            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class, () -> factory.create(Optional.of(adapter)));

            assertTrue(failure.getMessage().contains(adapter), failure.getMessage());
            assertTrue(failure.getMessage().contains("not implemented"), failure.getMessage());
            assertTrue(failure.getMessage().contains("no fallback"), failure.getMessage());
        }
    }

    @Test
    void unknownAdapterIsRejected() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class, () -> factory.create(Optional.of("bogus")));

        assertTrue(failure.getMessage().contains("Unsupported upload adapter 'bogus'"), failure.getMessage());
        assertTrue(failure.getMessage().contains("dry-run"), failure.getMessage());
    }
}
