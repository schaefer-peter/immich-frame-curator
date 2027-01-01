package dev.schaefer.immich.manifest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;

public enum BatchStatus {
    SUCCESS("success"),
    PARTIAL("partial"),
    FAILED("failed"),
    DISCARDED("discarded");

    private final String value;

    BatchStatus(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static BatchStatus fromValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("Batch status must not be null");
        }
        return Arrays.stream(values())
                .filter(status -> status.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unsupported batch status: " + value));
    }
}
