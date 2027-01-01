package dev.schaefer.immich.manifest;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Arrays;

public enum ItemStatus {
    UPLOADED("uploaded"),
    SKIPPED("skipped"),
    FAILED("failed");

    private final String value;

    ItemStatus(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static ItemStatus fromValue(String value) {
        if (value == null) {
            throw new IllegalArgumentException("Item status must not be null");
        }
        return Arrays.stream(values())
                .filter(status -> status.value.equals(value))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "Unsupported item status: " + value));
    }
}
