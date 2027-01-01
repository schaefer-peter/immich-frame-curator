package dev.schaefer.immich.sidecar.application;

import dev.schaefer.immich.sidecar.config.SidecarConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public record SidecarRunSettings(
        long delayBetweenAssetsMs,
        int maxAttempts,
        List<Long> retryBackoffMs,
        double minSuccessRatio) {

    public static final long DEFAULT_DELAY_BETWEEN_ASSETS_MS = 2000;
    public static final int DEFAULT_MAX_ATTEMPTS = 3;
    public static final List<Long> DEFAULT_RETRY_BACKOFF_MS = List.of(2000L, 4000L, 8000L);
    public static final double DEFAULT_MIN_SUCCESS_RATIO = 1.0;

    public SidecarRunSettings {
        if (delayBetweenAssetsMs < 0) {
            throw new IllegalArgumentException("sidecar.upload.delay-between-assets-ms must not be negative");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("sidecar.upload.max-attempts must be at least 1");
        }
        retryBackoffMs = retryBackoffMs == null ? List.of() : List.copyOf(retryBackoffMs);
        for (Long delay : retryBackoffMs) {
            if (delay == null || delay < 0) {
                throw new IllegalArgumentException(
                        "sidecar.upload.retry-backoff-ms values must be non-negative");
            }
        }
        if (!Double.isFinite(minSuccessRatio) || minSuccessRatio < 0.0 || minSuccessRatio > 1.0) {
            throw new IllegalArgumentException(
                    "sidecar.cleanup.min-success-ratio must be between 0.0 and 1.0 inclusive");
        }
    }

    public static SidecarRunSettings defaults() {
        return new SidecarRunSettings(
                DEFAULT_DELAY_BETWEEN_ASSETS_MS,
                DEFAULT_MAX_ATTEMPTS,
                DEFAULT_RETRY_BACKOFF_MS,
                DEFAULT_MIN_SUCCESS_RATIO);
    }

    public static SidecarRunSettings from(SidecarConfig config) {
        Objects.requireNonNull(config, "config");
        SidecarConfig.Upload upload = Objects.requireNonNull(config.upload(), "config.upload");
        SidecarConfig.Cleanup cleanup = Objects.requireNonNull(config.cleanup(), "config.cleanup");
        return new SidecarRunSettings(
                upload.delayBetweenAssetsMs(),
                upload.maxAttempts(),
                parseBackoff(upload.retryBackoffMs()),
                cleanup.minSuccessRatio());
    }

    public long backoffMillisForRetry(int retryNumber) {
        if (retryNumber < 1) {
            throw new IllegalArgumentException("retryNumber must be at least 1");
        }
        if (retryBackoffMs.isEmpty()) {
            return 0;
        }
        int index = Math.min(retryNumber - 1, retryBackoffMs.size() - 1);
        return retryBackoffMs.get(index);
    }

    private static List<Long> parseBackoff(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        List<Long> values = new ArrayList<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            long parsed;
            try {
                parsed = Long.parseLong(trimmed);
            } catch (NumberFormatException failure) {
                throw new IllegalArgumentException(
                        "sidecar.upload.retry-backoff-ms contains a non-integer value: " + trimmed, failure);
            }
            values.add(parsed);
        }
        return List.copyOf(values);
    }
}
