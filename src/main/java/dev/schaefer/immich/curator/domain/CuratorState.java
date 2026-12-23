package dev.schaefer.immich.curator.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public record CuratorState(
        Map<String, Instant> lastShownAt,
        List<UploadedAsset> uploadedAssets,
        List<PendingUpload> pendingUploads,
        LocalDate lastSuccessfulRunDate) {

    public CuratorState {
        lastShownAt = lastShownAt == null ? Map.of() : Map.copyOf(lastShownAt);
        uploadedAssets = uploadedAssets == null ? List.of() : List.copyOf(uploadedAssets);
        pendingUploads = pendingUploads == null ? List.of() : List.copyOf(pendingUploads);
    }

    public CuratorState(
            Map<String, Instant> lastShownAt,
            List<UploadedAsset> uploadedAssets,
            List<PendingUpload> pendingUploads) {
        this(lastShownAt, uploadedAssets, pendingUploads, null);
    }

    public static CuratorState empty() {
        return new CuratorState(Map.of(), List.of(), List.of(), null);
    }
}
