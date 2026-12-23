package dev.schaefer.immich.curator.adapters.sink;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.time.LocalDate;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ManifestItem(
        String assetId,
        String fileName,
        String stagedFile,
        String sha256,
        Instant capturedAt,
        LocalDate captureDate,
        Integer width,
        Integer height) {
}
