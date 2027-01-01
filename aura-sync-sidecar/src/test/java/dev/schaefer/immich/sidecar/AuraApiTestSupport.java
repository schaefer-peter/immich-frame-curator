package dev.schaefer.immich.sidecar;

import dev.schaefer.immich.manifest.CleanupPolicy;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.manifest.ManifestWindow;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraApiConfig;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpClient;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpRequest;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpResponse;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3UploadRequest;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3UploadResult;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3Uploader;
import dev.schaefer.immich.sidecar.domain.LocalIdentifiers;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.domain.PresentationMode;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

final class AuraApiTestSupport {

    static final Instant GENERATED_AT = Instant.parse("2026-12-22T11:00:00Z");
    static final Instant CAPTURED_AT = Instant.parse("2019-07-04T12:00:00Z");
    static final LocalDate CAPTURE_DATE = LocalDate.of(2019, 7, 4);
    static final byte[] IMAGE_BYTES = "hello".getBytes(StandardCharsets.UTF_8);
    static final String LOCAL_IDENTIFIER = "4184a2ea-a1fe-5eff-8ef7-e6df58de79bf";

    private AuraApiTestSupport() {
    }

    static UploadRequest uploadRequest() {
        return uploadRequest(1600, 1200);
    }

    static UploadRequest uploadRequest(int width, int height) {
        return uploadRequest(width, height, CAPTURED_AT);
    }

    static UploadRequest uploadRequest(int width, int height, Instant capturedAt) {
        ManifestItem item = new ManifestItem(
                "asset-a",
                "asset-a.jpg",
                "batches/batch-1/asset-a.jpg",
                "sha",
                capturedAt,
                CAPTURE_DATE,
                width,
                height);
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
                LocalIdentifiers.forAsset("aura", "asset-a"),
                new PreparedImage(IMAGE_BYTES, "image/jpeg", width, height));
    }

    static AuraApiConfig tokenConfig(Path tokenCacheFile) {
        return config(
                tokenCacheFile,
                "frame-1",
                Set.of("frame-1"),
                "user-1",
                "token-secret",
                false,
                null,
                null);
    }

    static AuraApiConfig config(
            Path tokenCacheFile,
            String frameId,
            Set<String> allowedFrames,
            String userId,
            String authToken,
            boolean loginEnabled,
            String email,
            String password) {
        return new AuraApiConfig(
                "https://api.pushd.com/v5",
                frameId,
                allowedFrames,
                userId,
                authToken,
                loginEnabled,
                email,
                password,
                tokenCacheFile,
                "us-east-1",
                "us-east-1:b92826c0-8274-43db-abff-136977c13598",
                "images.senseapp.co");
    }

    static AuraApiConfig configWithPresentation(
            Path tokenCacheFile, PresentationMode landscape, PresentationMode portrait) {
        return new AuraApiConfig(
                "https://api.pushd.com/v5",
                "frame-1",
                Set.of("frame-1"),
                "user-1",
                "token-secret",
                false,
                null,
                null,
                tokenCacheFile,
                "us-east-1",
                "us-east-1:b92826c0-8274-43db-abff-136977c13598",
                "images.senseapp.co",
                landscape,
                portrait);
    }

    static AuraHttpResponse json(int status, String body) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("content-type", "application/json");
        return new AuraHttpResponse(status, body, headers);
    }

    static final class FakeAuraHttpClient implements AuraHttpClient {

        final List<AuraHttpRequest> requests = new ArrayList<>();
        private final Function<AuraHttpRequest, AuraHttpResponse> handler;

        FakeAuraHttpClient(Function<AuraHttpRequest, AuraHttpResponse> handler) {
            this.handler = handler;
        }

        @Override
        public AuraHttpResponse send(AuraHttpRequest request) {
            requests.add(request);
            return handler.apply(request);
        }
    }

    static final class FakeS3Uploader implements AuraS3Uploader {

        final List<AuraS3UploadRequest> requests = new ArrayList<>();
        RuntimeException failure;

        @Override
        public AuraS3UploadResult upload(AuraS3UploadRequest request) {
            requests.add(request);
            if (failure != null) {
                throw failure;
            }
            return new AuraS3UploadResult(request.key(), "\"etag\"");
        }
    }
}
