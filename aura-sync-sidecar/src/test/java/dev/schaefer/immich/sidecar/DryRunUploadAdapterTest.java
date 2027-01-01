package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.sidecar.adapters.upload.DryRunUploadAdapter;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class DryRunUploadAdapterTest {

    @Test
    void uploadReportsSimulatedSuccessWithoutSinkAssetIdAndCleanupIsNoOp() {
        Instant generatedAt = Instant.parse("2026-12-22T12:00:00Z");
        Instant capturedAt = Instant.parse("2025-12-22T10:00:00Z");
        ManifestItem item = new ManifestItem(
                "asset-a",
                "a.jpg",
                "batches/batch-1/asset-a.jpg",
                "sha",
                capturedAt,
                LocalDate.of(2025, 12, 22),
                4,
                3);
        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                "batch-1",
                generatedAt,
                Manifest.SINK_ID,
                false,
                new ManifestWindow(LocalDate.of(2026, 12, 22), 14, 14),
                CleanupPolicy.REPLACE_TRACKED,
                List.of(item));
        UploadRequest request = new UploadRequest(
                manifest,
                item,
                "local-identifier",
                new PreparedImage("image-bytes".getBytes(StandardCharsets.UTF_8), "image/jpeg", 4, 3));
        DryRunUploadAdapter adapter = new DryRunUploadAdapter();

        UploadOutcome outcome = adapter.upload(request);

        assertEquals("dry-run", adapter.adapterName());
        assertEquals(ItemStatus.UPLOADED, outcome.status());
        assertNull(outcome.sinkAssetId());
        assertNull(outcome.error());
        assertEquals(1, outcome.attempts());

        CleanupOutcome cleanup = adapter.cleanup(
                new CleanupRequest("aura", List.of(new CleanupAsset("sink-1", "local-1"))));

        assertTrue(cleanup.success());
        assertTrue(cleanup.removedSinkAssetIds().isEmpty());
        assertTrue(cleanup.failedSinkAssetIds().isEmpty());
        assertNull(cleanup.error());
    }
}
