package dev.schaefer.immich.sidecar.adapters.upload.aura;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Default {@link AuraHttpClient} implementation using {@link java.net.http.HttpClient}. Never logs
 * request headers or bodies, since they can contain credentials.
 */
public final class JdkAuraHttpClient implements AuraHttpClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private final HttpClient client;

    public JdkAuraHttpClient() {
        this.client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public AuraHttpResponse send(AuraHttpRequest request) {
        Objects.requireNonNull(request, "request");
        HttpRequest.Builder builder = HttpRequest.newBuilder(request.uri()).timeout(REQUEST_TIMEOUT);
        for (Map.Entry<String, String> header : request.headers().entrySet()) {
            builder.header(header.getKey(), header.getValue());
        }
        HttpRequest.BodyPublisher publisher = request.body() == null || request.body().isEmpty()
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(request.body(), StandardCharsets.UTF_8);
        builder.method(request.method(), publisher);
        try {
            HttpResponse<String> response = client.send(
                    builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Map<String, String> headers = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : response.headers().map().entrySet()) {
                List<String> values = entry.getValue();
                headers.put(entry.getKey(), values == null || values.isEmpty() ? "" : values.get(0));
            }
            String body = response.body() == null ? "" : response.body();
            return new AuraHttpResponse(response.statusCode(), body, headers);
        } catch (IOException failure) {
            throw new AuraApiException("Aura API HTTP transport error: " + safeMessage(failure));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AuraApiException("Aura API HTTP request was interrupted");
        }
    }

    private static String safeMessage(Exception failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }
}
