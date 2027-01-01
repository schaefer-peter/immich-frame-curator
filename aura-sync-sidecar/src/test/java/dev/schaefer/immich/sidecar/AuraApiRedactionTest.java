package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.sidecar.adapters.upload.AuraApiUploadAdapter;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraApiConfig;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpClient;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpRequest;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpResponse;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3Uploader;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AuraApiRedactionTest {

    private static final Instant GENERATED_AT = Instant.parse("2026-12-22T11:00:00Z");
    private static final Instant CAPTURED_AT = Instant.parse("2019-07-04T12:00:00Z");
    private static final LocalDate CAPTURE_DATE = LocalDate.of(2019, 7, 4);
    private static final String LOCAL_IDENTIFIER = "4184a2ea-a1fe-5eff-8ef7-e6df58de79bf";

    @TempDir
    Path tempDir;

    @Test
    void loginDerivedTokenIsRedactedFromUploadAndCleanupErrors() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path cacheFile = stateDir.resolve("sidecar/aura-token.json");
        AuraApiConfig config = new AuraApiConfig(
                "https://api.pushd.com/v5",
                "frame-1",
                Set.of("frame-1"),
                null,
                null,
                true,
                "operator@example.test",
                "pw-secret-123",
                cacheFile,
                "us-east-1",
                "us-east-1:b92826c0-8274-43db-abff-136977c13598",
                "images.senseapp.co");
        AtomicInteger framesCalls = new AtomicInteger();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.endsWith("/login.json")) {
                return json(
                        200,
                        "{\"result\":{\"current_user\":{"
                                + "\"id\":\"user-login\",\"auth_token\":\"login-token-secret\"}}}");
            }
            if (path.endsWith("/frames.json")) {
                if (framesCalls.getAndIncrement() == 0) {
                    return json(
                            500,
                            "{\"error\":\"frames failed for login-token-secret and user-login\"}");
                }
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.endsWith("/remove_asset.json")) {
                return json(500, "{\"error\":\"remove failed login-token-secret for user-login\"}");
            }
            throw new AssertionError("Unexpected request: " + request.uri());
        });

        UploadOutcome uploadOutcome =
                new AuraApiUploadAdapter(config, httpClient, failingS3Uploader()).upload(uploadRequest());

        assertEquals(ItemStatus.FAILED, uploadOutcome.status());
        assertTrue(uploadOutcome.error().contains("500"), uploadOutcome.error());
        assertFalse(uploadOutcome.error().contains("login-token-secret"), uploadOutcome.error());
        assertFalse(uploadOutcome.error().contains("user-login"), uploadOutcome.error());
        assertTrue(uploadOutcome.error().contains("REDACTED"), uploadOutcome.error());
        assertTrue(Files.isRegularFile(cacheFile));

        CleanupOutcome cleanupOutcome = new AuraApiUploadAdapter(config, httpClient, failingS3Uploader())
                .cleanup(new CleanupRequest("aura", List.of(new CleanupAsset("sink-old", "local-old"))));

        assertFalse(cleanupOutcome.success());
        assertTrue(cleanupOutcome.error().contains("500"), cleanupOutcome.error());
        assertFalse(cleanupOutcome.error().contains("login-token-secret"), cleanupOutcome.error());
        assertFalse(cleanupOutcome.error().contains("user-login"), cleanupOutcome.error());
        assertTrue(cleanupOutcome.error().contains("REDACTED"), cleanupOutcome.error());
    }

    private static AuraS3Uploader failingS3Uploader() {
        return request -> {
            throw new AssertionError("S3 upload must not be called");
        };
    }

    private static UploadRequest uploadRequest() {
        ManifestItem item = new ManifestItem(
                "asset-a",
                "asset-a.jpg",
                "batches/batch-1/asset-a.jpg",
                "a".repeat(64),
                CAPTURED_AT,
                CAPTURE_DATE,
                1600,
                1200);
        Manifest manifest = new Manifest(
                Manifest.CURRENT_SCHEMA_VERSION,
                "batch-1",
                GENERATED_AT,
                Manifest.SINK_ID,
                false,
                new ManifestWindow(LocalDate.of(2026, 12, 22), 14, 14),
                CleanupPolicy.REPLACE_TRACKED,
                List.of(item));
        return new UploadRequest(
                manifest,
                item,
                LOCAL_IDENTIFIER,
                new PreparedImage("hello".getBytes(StandardCharsets.UTF_8), "image/jpeg", 1600, 1200));
    }

    private static AuraHttpResponse json(int status, String body) {
        return new AuraHttpResponse(status, body, java.util.Map.of());
    }

    private static final class FakeAuraHttpClient implements AuraHttpClient {

        private final java.util.function.Function<AuraHttpRequest, AuraHttpResponse> handler;
        private final List<AuraHttpRequest> requests = new ArrayList<>();

        private FakeAuraHttpClient(java.util.function.Function<AuraHttpRequest, AuraHttpResponse> handler) {
            this.handler = handler;
        }

        @Override
        public AuraHttpResponse send(AuraHttpRequest request) {
            requests.add(request);
            return handler.apply(request);
        }
    }
}
