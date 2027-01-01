package dev.schaefer.immich.sidecar.adapters.upload.aura;

import java.net.URI;
import java.util.Map;
import java.util.Objects;

public record AuraHttpRequest(
        String method,
        URI uri,
        Map<String, String> headers,
        String body) {

    public AuraHttpRequest {
        Objects.requireNonNull(method, "method");
        if (method.isBlank()) {
            throw new IllegalArgumentException("method must not be blank");
        }
        Objects.requireNonNull(uri, "uri");
        headers = headers == null ? Map.of() : Map.copyOf(headers);
        body = body == null ? "" : body;
    }
}
