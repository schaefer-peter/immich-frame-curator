package dev.schaefer.immich.curator.adapters.sink;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.LocalDate;

@JsonIgnoreProperties(ignoreUnknown = true)
public record ManifestWindow(
        LocalDate referenceDate,
        int daysBefore,
        int daysAfter) {
}
