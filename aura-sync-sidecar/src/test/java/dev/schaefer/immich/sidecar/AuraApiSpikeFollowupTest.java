package dev.schaefer.immich.sidecar;

import static dev.schaefer.immich.sidecar.AuraApiTestSupport.LOCAL_IDENTIFIER;
import static dev.schaefer.immich.sidecar.AuraApiTestSupport.json;
import static dev.schaefer.immich.sidecar.AuraApiTestSupport.tokenConfig;
import static dev.schaefer.immich.sidecar.AuraApiTestSupport.uploadRequest;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.sidecar.AuraApiTestSupport.FakeAuraHttpClient;
import dev.schaefer.immich.sidecar.AuraApiTestSupport.FakeS3Uploader;
import dev.schaefer.immich.sidecar.adapters.upload.AuraApiUploadAdapter;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraApiConfig;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpRequest;
import dev.schaefer.immich.sidecar.ports.CleanupAsset;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class AuraApiSpikeFollowupTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void cleanupRemovesOnlyRequestedAssetsThroughRemoveAssetEndpointWithAuthHeaders() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
        List<String> attemptedLocalIdentifiers = new ArrayList<>();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.equals("/v5/frames/frame-1/remove_asset.json")) {
                JsonNode body = objectMapper.readTree(request.body());
                assertTrue(body.at("/assets/0/asset_id").isMissingNode());
                attemptedLocalIdentifiers.add(body.at("/assets/0/asset_local_identifier").asString());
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
    void cleanupPacesRemovalsBetweenTargetsWithConfiguredDelay() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
        List<String> attemptedLocalIdentifiers = new ArrayList<>();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.equals("/v5/frames/frame-1/remove_asset.json")) {
                JsonNode body = objectMapper.readTree(request.body());
                attemptedLocalIdentifiers.add(body.at("/assets/0/asset_local_identifier").asString());
                return json(200, "{\"number_failed\":0}");
            }
            throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
        List<Long> sleeps = new ArrayList<>();
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(
                config, httpClient, new FakeS3Uploader(), 1500L, sleeps::add);

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest(
                "aura",
                List.of(
                        new CleanupAsset("sink-1", "local-sink-1"),
                        new CleanupAsset("sink-2", "local-sink-2"),
                        new CleanupAsset("sink-3", "local-sink-3"))));

        assertTrue(outcome.success());
        assertEquals(Set.of("sink-1", "sink-2", "sink-3"), outcome.removedSinkAssetIds());
        assertEquals(
                List.of("local-sink-1", "local-sink-2", "local-sink-3"), attemptedLocalIdentifiers);
        assertEquals(List.of(1500L, 1500L), sleeps);
    }

    @Test
    void cleanupPacingSkipsSleepForSingleTargetOrAbort() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
        FakeAuraHttpClient singleTargetClient = new FakeAuraHttpClient(request -> {
            if (request.uri().getPath().equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            return json(200, "{\"number_failed\":0}");
        });
        List<Long> singleTargetSleeps = new ArrayList<>();
        AuraApiUploadAdapter singleTargetAdapter = new AuraApiUploadAdapter(
                config, singleTargetClient, new FakeS3Uploader(), 1500L, singleTargetSleeps::add);

        CleanupOutcome single = singleTargetAdapter.cleanup(new CleanupRequest(
                "aura", List.of(new CleanupAsset("sink-1", "local-sink-1"))));

        assertTrue(single.success());
        assertTrue(singleTargetSleeps.isEmpty(), singleTargetSleeps.toString());

        FakeAuraHttpClient abortClient = new FakeAuraHttpClient(request -> {
            if (request.uri().getPath().equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            return json(429, "{\"error\":\"too many requests\"}");
        });
        List<Long> abortSleeps = new ArrayList<>();
        AuraApiUploadAdapter abortAdapter = new AuraApiUploadAdapter(
                config, abortClient, new FakeS3Uploader(), 1500L, abortSleeps::add);

        CleanupOutcome aborted = abortAdapter.cleanup(new CleanupRequest(
                "aura",
                List.of(
                        new CleanupAsset("sink-1", "local-sink-1"),
                        new CleanupAsset("sink-2", "local-sink-2"))));

        assertFalse(aborted.success());
        assertTrue(aborted.retryable());
        assertTrue(abortSleeps.isEmpty(), abortSleeps.toString());
    }

    @Test
    void cleanupWithNoTrackedIdsDoesNotCallApi() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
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
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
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
        assertFalse(outcome.retryable());
        assertTrue(outcome.removedSinkAssetIds().isEmpty());
        assertEquals(Set.of("sink-1", "sink-2"), outcome.failedSinkAssetIds());
        assertTrue(outcome.error().contains("remove_asset"), outcome.error());
        assertFalse(outcome.error().contains("token-secret"), outcome.error());
        assertEquals(3, httpClient.requests.size());
    }

    @Test
    void cleanupContinuesPastPermanentPerAssetFailureAndRemovesLaterAssets() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
        List<String> attempted = new ArrayList<>();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.equals("/v5/frames/frame-1/remove_asset.json")) {
                JsonNode body = objectMapper.readTree(request.body());
                String localId = body.at("/assets/0/asset_local_identifier").asString();
                attempted.add(localId);
                if ("local-sink-1".equals(localId)) {
                    return json(200, "{\"number_failed\":1,\"error\":\"already gone\"}");
                }
                return json(200, "{\"number_failed\":0}");
            }
            throw new AssertionError("Unexpected request: " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest(
                "aura",
                List.of(
                        new CleanupAsset("sink-1", "local-sink-1"),
                        new CleanupAsset("sink-2", "local-sink-2"),
                        new CleanupAsset("sink-3", "local-sink-3"))));

        assertFalse(outcome.success());
        assertFalse(outcome.retryable());
        assertEquals(Set.of("sink-2", "sink-3"), outcome.removedSinkAssetIds());
        assertEquals(Set.of("sink-1"), outcome.failedSinkAssetIds());
        assertTrue(outcome.error().contains("remove_asset"), outcome.error());
        assertEquals(List.of("local-sink-1", "local-sink-2", "local-sink-3"), attempted);
        assertEquals(4, httpClient.requests.size());
    }

    @Test
    void cleanupRetryableRateLimitAbortsRemainingTargetsForRetry() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.equals("/v5/frames/frame-1/remove_asset.json")) {
                return json(429, "{\"error\":\"too many requests\"}");
            }
            throw new AssertionError("Unexpected request: " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest(
                "aura",
                List.of(
                        new CleanupAsset("sink-1", "local-sink-1"),
                        new CleanupAsset("sink-2", "local-sink-2"),
                        new CleanupAsset("sink-3", "local-sink-3"))));

        assertFalse(outcome.success());
        assertTrue(outcome.retryable());
        assertTrue(outcome.removedSinkAssetIds().isEmpty());
        assertEquals(Set.of("sink-1", "sink-2", "sink-3"), outcome.failedSinkAssetIds());
        assertTrue(outcome.error().contains("429"), outcome.error());
        assertEquals(2, httpClient.requests.size());
    }

    @Test
    void cleanup401FailsClearlyWithoutRetryLoop() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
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
        assertFalse(outcome.retryable());
        assertTrue(outcome.removedSinkAssetIds().isEmpty());
        assertEquals(Set.of("sink-1"), outcome.failedSinkAssetIds());
        assertTrue(outcome.error().contains("401"), outcome.error());
        assertFalse(outcome.error().contains("token-secret"), outcome.error());
        assertEquals(2, httpClient.requests.size());
    }

    @Test
    void updateTakenAtDateFailureIsClassifiedAndStopsBeforeCrop() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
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
            assertEquals("sink-123", outcome.sinkAssetId(), "HTTP " + status);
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
            assertEquals("sink-123", outcome.sinkAssetId(), "HTTP " + status);
            assertFalse(outcome.retryable(), "HTTP " + status);
            assertEquals(4, httpClient.requests.size());
        }
    }

    @Test
    void updateTakenAtDateRequiresAssetWrapperInSuccessfulResponse() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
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
            assertEquals("sink-123", outcome.sinkAssetId(), body);
            assertTrue(outcome.error().contains("update_taken_at_date")
                    || outcome.error().contains("date rejected"), outcome.error());
            assertEquals(4, httpClient.requests.size());
        }
    }

    @Test
    void reuploadWithChangedCaptureDateCallsUpdateTakenAtWithCurrentManifestDate() {
        AuraApiConfig config = tokenConfig(tempDir.resolve("aura-token.json"));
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
        assertEquals("2019-07-04T12:00:00.000000Z", updateBodies.get(0).get("taken_at").asString());
        assertEquals("sink-123", updateBodies.get(1).get("id").asString());
        assertEquals("2021-05-06T07:08:09.000000Z", updateBodies.get(1).get("taken_at").asString());
    }
}
