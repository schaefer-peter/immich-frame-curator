package dev.schaefer.immich.sidecar.domain;

import java.util.Locale;

/**
 * Per-orientation framing applied to Aura assets through the visible-area/crop mechanism.
 */
public enum PresentationMode {

    CROP,
    FIT;

    public static PresentationMode parse(String raw, String propertyKey, String environmentKey) {
        String location = propertyKey + " (" + environmentKey + ")";
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    location + " must be one of crop, fit; got blank value");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "crop" -> CROP;
            case "fit" -> FIT;
            default -> throw new IllegalArgumentException(
                    location + " must be one of crop, fit; got: " + raw.trim());
        };
    }
}
