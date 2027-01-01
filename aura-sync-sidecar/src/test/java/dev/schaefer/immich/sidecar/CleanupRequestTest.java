package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class CleanupRequestTest {

    @Test
    void cleanupAssetRequiresNonBlankSinkAssetIdAndLocalIdentifier() {
        for (String sinkAssetId : Arrays.asList(null, "", "  ")) {
            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class,
                    () -> new CleanupAsset(sinkAssetId, "local-1"));
            assertTrue(failure.getMessage().contains("sink asset ID"), failure.getMessage());
        }
        for (String localIdentifier : Arrays.asList(null, "", "  ")) {
            IllegalArgumentException failure = assertThrows(
                    IllegalArgumentException.class,
                    () -> new CleanupAsset("sink-1", localIdentifier));
            assertTrue(failure.getMessage().contains("local identifier"), failure.getMessage());
        }
    }

    @Test
    void cleanupRequestCopiesAssetsAndRejectsNullElements() {
        CleanupRequest empty = new CleanupRequest("aura", (List<CleanupAsset>) null);
        assertTrue(empty.assets().isEmpty());

        CleanupAsset asset = new CleanupAsset("sink-1", "local-1");
        CleanupRequest request = new CleanupRequest("aura", List.of(asset));
        assertEquals(List.of(asset), request.assets());

        assertThrows(
                NullPointerException.class,
                () -> new CleanupRequest("aura", Arrays.asList(asset, null)));
    }
}
