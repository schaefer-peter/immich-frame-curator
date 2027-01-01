package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3UploadRequest;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3UploadResult;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3Uploader;
import dev.schaefer.immich.sidecar.domain.LocalIdentifiers;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class AuraApiSpikeFollowupTest {

    private static final Instant GENERATED_AT = Instant.parse("2026-12-22T11:00:00Z");
    private static final Instant CAPTURED_AT = Instant.parse("2019-07-04T12:00:00Z");
    private static final LocalDate CAPTURE_DATE = LocalDate.of(2019, 7, 4);
    private static final byte[] IMAGE_BYTES = "hello".getBytes(StandardCharsets.UTF_8);
    private static final String LOCAL_IDENTIFIER = "4184a2ea-a1fe-5eff-8ef7-e6df58de79bf";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void cleanupRemovesOnlyRequestedAssetsThroughRemoveAssetEndpointWithAuthHeaders() {
        AuraApiConfig config = tokenConfig();
        List<String> attemptedLocalIdentifiers = new ArrayList<>();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.equals("/v5/frames/frame-1/remove_asset.json")) {
                try {
                    JsonNode body = objectMapper.readTree(request.body());
                    assertTrue(body.at("/assets/0/asset_id").isMissingNode());
                    attemptedLocalIdentifiers.add(
                            body.at("/assets/0/asset_local_identifier").asString());
                } catch (RuntimeException failure) {
                    throw failure;
                }
                return json(200, "{\"number_failed\":0}");
            }
            throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());
        CleanupRequest cleanupRequest = new CleanupRequest(
                "aura",
                List.of(
                        new CleanupAsset("sink-2", "local-sink-2"),
                        new CleanupAsset("sink-1", "local-sink-1")));

        CleanupOutcome outcome = adapter.cleanup(cleanupRequest);

        assertTrue(outcome.success());
        assertEquals(Set.of("sink-1", "sink-2"), outcome.removedSinkAssetIds());
        assertTrue(outcome.failedSinkAssetIds().isEmpty());
        assertNull(outcome.error());
        assertEquals(List.of("local-sink-1", "local-sink-2"), attemptedLocalIdentifiers);
        List<AuraHttpRequest> requests = httpClient.requests;
        assertEquals(3, requests.size());
        assertEquals("/v5/frames.json", requests.get(0).uri().getPath());
        for (AuraHttpRequest removeRequest : requests.subList(1, requests.size())) {
            assertEquals("POST", removeRequest.method());
            assertEquals(
                    "https://api.pushd.com/v5/frames/frame-1/remove_asset.json",
                    removeRequest.uri().toString());
            assertEquals("user-1", removeRequest.headers().get("x-user-id"));
            assertEquals("token-secret", removeRequest.headers().get("x-token-auth"));
            assertFalse(removeRequest.body().contains("token-secret"), removeRequest.body());
        }
    }

    @Test
    void cleanupWithNoTrackedIdsDoesNotCallApi() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(
                request -> {
                    throw new AssertionError("HTTP must not be called for empty cleanup");
                });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest("aura", List.of()));

        assertTrue(outcome.success());
        assertTrue(outcome.removedSinkAssetIds().isEmpty());
        assertTrue(outcome.failedSinkAssetIds().isEmpty());
        assertTrue(httpClient.requests.isEmpty());
    }

    @Test
    void cleanupFailureReportsFailedIdsAndRetainsErrorWithoutSecretLeak() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.equals("/v5/frames/frame-1/remove_asset.json")) {
                return json(200, "{\"number_failed\":1,\"error\":\"cannot remove token-secret\"}");
            }
            throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest(
                "aura",
                List.of(
                        new CleanupAsset("sink-1", "local-sink-1"),
                        new CleanupAsset("sink-2", "local-sink-2"))));

        assertFalse(outcome.success());
        assertTrue(outcome.removedSinkAssetIds().isEmpty());
        assertEquals(Set.of("sink-1", "sink-2"), outcome.failedSinkAssetIds());
        assertTrue(outcome.error().contains("remove_asset"), outcome.error());
        assertFalse(outcome.error().contains("token-secret"), outcome.error());
        assertEquals(2, httpClient.requests.size());
    }

    @Test
    void cleanup401FailsClearlyWithoutRetryLoop() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            return json(401, "{\"error\":\"bad token token-secret\"}");
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest(
                "aura", List.of(new CleanupAsset("sink-1", "local-sink-1"))));

        assertFalse(outcome.success());
        assertTrue(outcome.removedSinkAssetIds().isEmpty());
        assertEquals(Set.of("sink-1"), outcome.failedSinkAssetIds());
        assertTrue(outcome.error().contains("401"), outcome.error());
        assertFalse(outcome.error().contains("token-secret"), outcome.error());
        assertEquals(2, httpClient.requests.size());
    }

    @Test
    void updateTakenAtDateFailureIsClassifiedAndStopsBeforeCrop() {
        AuraApiConfig config = tokenConfig();
        for (int status : List.of(429, 500, 503)) {
            FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> switch (request.uri().getPath()) {
                case "/v5/frames.json" -> json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
                case "/v5/frames/frame-1/select_asset.json" -> json(200, "{\"number_failed\":0}");
                case "/v5/assets/batch_update.json" -> json(
                        200,
                        "{\"successes\":[{\"local_identifier\":\""
                                + LOCAL_IDENTIFIER
                                + "\",\"id\":\"sink-123\"}]}");
                case "/v5/assets/update_taken_at_date.json" ->
                        json(status, "{\"error\":\"date failed token-secret\"}");
                default -> throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
            });
            AuraApiUploadAdapter adapter =
                    new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

            UploadOutcome outcome = adapter.upload(uploadRequest());

            assertEquals(ItemStatus.FAILED, outcome.status(), "HTTP " + status);
            assertNull(outcome.sinkAssetId());
            assertTrue(outcome.retryable(), "HTTP " + status);
            assertTrue(outcome.error().contains("update_taken_at_date"), outcome.error());
            assertFalse(outcome.error().contains("token-secret"), outcome.error());
            assertEquals(4, httpClient.requests.size());
        }

        for (int status : List.of(400, 401, 404)) {
            FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> switch (request.uri().getPath()) {
                case "/v5/frames.json" -> json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
                case "/v5/frames/frame-1/select_asset.json" -> json(200, "{\"number_failed\":0}");
                case "/v5/assets/batch_update.json" -> json(
                        200,
                        "{\"successes\":[{\"local_identifier\":\""
                                + LOCAL_IDENTIFIER
                                + "\",\"id\":\"sink-123\"}]}");
                case "/v5/assets/update_taken_at_date.json" -> json(status, "{\"error\":\"date rejected\"}");
                default -> throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
            });
            AuraApiUploadAdapter adapter =
                    new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

            UploadOutcome outcome = adapter.upload(uploadRequest());

            assertEquals(ItemStatus.FAILED, outcome.status(), "HTTP " + status);
            assertFalse(outcome.retryable(), "HTTP " + status);
            assertEquals(4, httpClient.requests.size());
        }
    }

    @Test
    void updateTakenAtDateRequiresAssetWrapperInSuccessfulResponse() {
        AuraApiConfig config = tokenConfig();
        for (String body : List.of(
                "{\"analytics_optout\":false}",
                "{\"asset\":null,\"analytics_optout\":false}",
                "{\"error\":\"date rejected by server\"}")) {
            FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> switch (request.uri().getPath()) {
                case "/v5/frames.json" -> json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
                case "/v5/frames/frame-1/select_asset.json" -> json(200, "{\"number_failed\":0}");
                case "/v5/assets/batch_update.json" -> json(
                        200,
                        "{\"successes\":[{\"local_identifier\":\""
                                + LOCAL_IDENTIFIER
                                + "\",\"id\":\"sink-123\"}]}");
                case "/v5/assets/update_taken_at_date.json" -> json(200, body);
                default -> throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
            });
            AuraApiUploadAdapter adapter =
                    new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

            UploadOutcome outcome = adapter.upload(uploadRequest());

            assertEquals(ItemStatus.FAILED, outcome.status(), body);
            assertFalse(outcome.retryable(), body);
            assertNull(outcome.sinkAssetId());
            assertTrue(outcome.error().contains("update_taken_at_date")
                    || outcome.error().contains("date rejected"), outcome.error());
            assertEquals(4, httpClient.requests.size());
        }
    }

    @Test
    void reuploadWithChangedCaptureDateCallsUpdateTakenAtWithCurrentManifestDate() {
        AuraApiConfig config = tokenConfig();
        List<JsonNode> updateBodies = new ArrayList<>();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.endsWith("/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.endsWith("/select_asset.json")) {
                return json(200, "{\"number_failed\":0}");
            }
            if (path.endsWith("/batch_update.json")) {
                return json(
                        200,
                        "{\"successes\":[{\"local_identifier\":\""
                                + LOCAL_IDENTIFIER
                                + "\",\"id\":\"sink-123\"}]}");
            }
            if (path.endsWith("/update_taken_at_date.json")) {
                updateBodies.add(objectMapper.readTree(request.body()));
                return json(200, "{\"asset\":{\"id\":\"sink-123\"},\"analytics_optout\":false}");
            }
            if (path.endsWith("/assets/crop.json")) {
                return json(200, "{\"asset\":{\"id\":\"sink-123\"}}");
            }
            throw new AssertionError("Unexpected request: " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        assertEquals(ItemStatus.UPLOADED, adapter.upload(uploadRequest()).status());
        Instant reuploadCapturedAt = Instant.parse("2021-05-06T07:08:09Z");
        assertEquals(
                ItemStatus.UPLOADED,
                adapter.upload(uploadRequest(1600, 1200, reuploadCapturedAt)).status());

        assertEquals(2, updateBodies.size());
        assertEquals("sink-123", updateBodies.get(0).get("id").asString());
        assertEquals("2019-07-04T12:00:00.000Z", updateBodies.get(0).get("taken_at").asString());
        assertEquals("sink-123", updateBodies.get(1).get("id").asString());
        assertEquals("2021-05-06T07:08:09.000Z", updateBodies.get(1).get("taken_at").asString());
    }

    @Test
    void cleanupRequiresLocalIdentifierForEachTarget() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            if (request.uri().getPath().equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest(
                "aura", List.of(new CleanupAsset("sink-1", null))));

        assertFalse(outcome.success());
        assertTrue(outcome.removedSinkAssetIds().isEmpty());
        assertEquals(Set.of("sink-1"), outcome.failedSinkAssetIds());
        assertTrue(outcome.error().contains("local_identifier"), outcome.error());
        assertEquals(1, httpClient.requests.size());
    }


    private UploadRequest uploadRequest() {
        return uploadRequest(1600, 1200, CAPTURED_AT);
    }

    private UploadRequest uploadRequest(int width, int height, Instant capturedAt) {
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

    private AuraApiConfig tokenConfig() {
        return new AuraApiConfig(
                "https://api.pushd.com/v5",
                "frame-1",
                Set.of("frame-1"),
                "user-1",
                "token-secret",
                false,
                null,
                null,
                tempDir.resolve("aura-token.json"),
                "us-east-1",
                "us-east-1:b92826c0-8274-43db-abff-136977c13598",
                "images.senseapp.co");
    }

    private static AuraHttpResponse json(int status, String body) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("content-type", "application/json");
        return new AuraHttpResponse(status, body, headers);
    }

    private static final class FakeAuraHttpClient implements AuraHttpClient {

        private final java.util.List<AuraHttpRequest> requests = new ArrayList<>();
        private final Function<AuraHttpRequest, AuraHttpResponse> handler;

        private FakeAuraHttpClient(Function<AuraHttpRequest, AuraHttpResponse> handler) {
            this.handler = handler;
        }

        @Override
        public AuraHttpResponse send(AuraHttpRequest request) {
            requests.add(request);
            return handler.apply(request);
        }
    }

    private static final class FakeS3Uploader implements AuraS3Uploader {

        private final java.util.List<AuraS3UploadRequest> requests = new ArrayList<>();

        @Override
        public AuraS3UploadResult upload(AuraS3UploadRequest request) {
            requests.add(request);
            return new AuraS3UploadResult(request.key(), "\"etag\"");
        }
    }
}
