package dev.schaefer.immich.manifest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;

public enum CleanupPolicy {
    REPLACE_TRACKED("replace-tracked"),
    NONE("none");

    public static final CleanupPolicy DEFAULT = REPLACE_TRACKED;

    private final String value;

    CleanupPolicy(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static CleanupPolicy fromValue(String value) {
        if (value == null) {
            return DEFAULT;
        }
        return Arrays.stream(values())
                .filter(policy -> policy.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unsupported cleanupPolicy: " + value));
    }
}
