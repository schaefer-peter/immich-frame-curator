package dev.schaefer.immich.manifest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;

public enum CleanupStatus {
    SKIPPED("skipped"),
    SUCCEEDED("succeeded"),
    FAILED("failed");

    public static final CleanupStatus DEFAULT = SKIPPED;

    private final String value;

    CleanupStatus(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static CleanupStatus fromValue(String value) {
        if (value == null) {
            return DEFAULT;
        }
        return Arrays.stream(values())
                .filter(status -> status.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unsupported cleanupStatus: " + value));
    }
}
