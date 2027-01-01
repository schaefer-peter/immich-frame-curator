package dev.schaefer.immich.manifest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.LocalDate;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ManifestWindow(
        LocalDate referenceDate,
        int daysBefore,
        int daysAfter) {
}
