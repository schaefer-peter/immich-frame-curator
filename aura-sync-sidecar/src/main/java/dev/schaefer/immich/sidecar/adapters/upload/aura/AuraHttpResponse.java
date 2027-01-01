package dev.schaefer.immich.sidecar.adapters.upload.aura;

import java.util.Map;
import java.util.Objects;

public record AuraHttpResponse(
        int statusCode,
        String body,
        Map<String, String> headers) {

    public AuraHttpResponse {
        if (statusCode < 0) {
            throw new IllegalArgumentException("statusCode must not be negative");
        }
        Objects.requireNonNull(body, "body");
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    public boolean isSuccessful() {
        return statusCode >= 200 && statusCode < 300;
    }
}
