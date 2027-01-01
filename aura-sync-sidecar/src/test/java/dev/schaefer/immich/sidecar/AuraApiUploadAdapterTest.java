package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
import dev.schaefer.immich.sidecar.domain.PresentationMode;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class AuraApiUploadAdapterTest {

    private static final Instant GENERATED_AT = Instant.parse("2026-12-22T11:00:00Z");
    private static final Instant CAPTURED_AT = Instant.parse("2019-07-04T12:00:00Z");
    private static final LocalDate CAPTURE_DATE = LocalDate.of(2019, 7, 4);
    private static final byte[] IMAGE_BYTES = "hello".getBytes(StandardCharsets.UTF_8);
    private static final String LOCAL_IDENTIFIER = "4184a2ea-a1fe-5eff-8ef7-e6df58de79bf";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void uploadsPreparedAssetThroughAuraApiFlow() throws IOException {
        AuraApiConfig config = tokenConfig();
        AuraHttpClient httpClient = new FakeAuraHttpClient(request -> switch (request.uri().getPath()) {
            case "/v5/frames.json" -> json(200, "{\"frames\":[{\"id\":\"frame-1\",\"name\":\"Aspen\"}]}");
            case "/v5/frames/frame-1/select_asset.json" -> json(200, "{\"number_failed\":0}");
            case "/v5/assets/batch_update.json" -> json(
                    200,
                    "{\"ids\":[\"sink-123\"],\"successes\":[{\"local_identifier\":\""
                            + LOCAL_IDENTIFIER
                            + "\",\"id\":\"sink-123\"}]}");
            case "/v5/assets/crop.json" -> json(200, "{\"asset\":{\"id\":\"sink-123\"}}");
            default -> throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.UPLOADED, outcome.status());
        assertEquals("sink-123", outcome.sinkAssetId());
        assertEquals(1, outcome.attempts());
        assertEquals("aura-api", adapter.adapterName());

        List<AuraHttpRequest> requests = ((FakeAuraHttpClient) httpClient).requests;
        assertEquals(4, requests.size());
        AuraHttpRequest frames = requests.get(0);
        assertEquals("GET", frames.method());
        assertEquals("https://api.pushd.com/v5/frames.json", frames.uri().toString());
        assertEquals("user-1", frames.headers().get("x-user-id"));
        assertEquals("token-secret", frames.headers().get("x-token-auth"));

        AuraHttpRequest select = requests.get(1);
        assertEquals("POST", select.method());
        assertEquals("https://api.pushd.com/v5/frames/frame-1/select_asset.json", select.uri().toString());
        assertEquals("user-1", select.headers().get("x-user-id"));
        assertEquals("token-secret", select.headers().get("x-token-auth"));
        JsonNode selectBody = objectMapper.readTree(select.body());
        assertEquals(
                LOCAL_IDENTIFIER,
                selectBody.at("/assets/0/asset_local_identifier").asString());

        assertEquals(1, s3Uploader.requests.size());
        AuraS3UploadRequest s3Request = s3Uploader.requests.get(0);
        assertEquals("images.senseapp.co", s3Request.bucket());
        assertEquals("us-east-1", s3Request.region());
        assertEquals("us-east-1:b92826c0-8274-43db-abff-136977c13598", s3Request.identityPoolId());
        assertEquals("image/jpeg", s3Request.contentType());
        assertArrayEquals(IMAGE_BYTES, s3Request.bytes());
        assertTrue(s3Request.key().endsWith(".jpg"), s3Request.key());

        AuraHttpRequest batchUpdate = requests.get(2);
        assertEquals("PUT", batchUpdate.method());
        assertEquals("https://api.pushd.com/v5/assets/batch_update.json", batchUpdate.uri().toString());
        assertEquals("user-1", batchUpdate.headers().get("x-user-id"));
        assertEquals("token-secret", batchUpdate.headers().get("x-token-auth"));
        JsonNode asset = objectMapper.readTree(batchUpdate.body()).at("/assets/0");
        assertEquals(LOCAL_IDENTIFIER, asset.get("local_identifier").asString());
        assertEquals(LOCAL_IDENTIFIER, LocalIdentifiers.forAsset("aura", "asset-a"));
        assertEquals("2019-07-04T12:00:00.000000Z", asset.get("taken_at").asString());
        assertEquals("XUFAKrxLKna5cZ2REBfFkg==", asset.get("md5_hash").asString());
        assertTrue(asset.get("selected").asBoolean());
        assertEquals(s3Request.key(), asset.get("file_name").asString());
        assertEquals(1600, asset.get("width").asInt());
        assertEquals(1200, asset.get("height").asInt());
        assertEquals("public.jpeg", asset.get("data_uti").asString());
    }

    @Test
    void uploadAppliesLandscapeCropPresentationByDefaultWithoutForcedDisplay() throws IOException {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> switch (request.uri().getPath()) {
            case "/v5/frames.json" -> json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            case "/v5/frames/frame-1/select_asset.json" -> json(200, "{\"number_failed\":0}");
            case "/v5/assets/batch_update.json" -> json(
                    200,
                    "{\"successes\":[{\"local_identifier\":\""
                            + LOCAL_IDENTIFIER
                            + "\",\"id\":\"sink-123\"}]}");
            case "/v5/assets/crop.json" -> json(200, "{\"asset\":{\"id\":\"sink-123\"}}");
            default -> throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        UploadOutcome outcome = adapter.upload(uploadRequest(1600, 900));

        assertEquals(ItemStatus.UPLOADED, outcome.status());
        assertEquals("sink-123", outcome.sinkAssetId());
        List<AuraHttpRequest> requests = httpClient.requests;
        assertEquals(4, requests.size());
        assertTrue(requests.stream().noneMatch(request -> request.uri().getPath().contains("goto")),
                "must not call goto/show-first");
        assertTrue(requests.stream().noneMatch(request -> request.uri().getPath().contains("show")),
                "must not call goto/show-first");
        AuraHttpRequest crop = requests.get(3);
        assertEquals("POST", crop.method());
        assertEquals("https://api.pushd.com/v5/assets/crop.json", crop.uri().toString());
        assertEquals("user-1", crop.headers().get("x-user-id"));
        assertEquals("token-secret", crop.headers().get("x-token-auth"));
        assertEquals("application/json", crop.headers().get("content-type"));
        JsonNode body = objectMapper.readTree(crop.body());
        assertEquals("sink-123", body.get("id").asString());
        assertEquals(LOCAL_IDENTIFIER, body.get("local_identifier").asString());
        assertEquals("user-1", body.get("user_id").asString());
        assertEquals(0, body.get("rotation_cw").asInt());
        String expectedCrop = "0.1250,0.0000,0.7500,1.0000";
        assertEquals(expectedCrop, body.get("user_landscape_rect").asString());
        assertEquals(expectedCrop, body.get("user_landscape_16_10_rect").asString());
        assertEquals(expectedCrop, body.get("user_portrait_rect").asString());
        assertEquals(expectedCrop, body.get("user_portrait_4_5_rect").asString());
    }

    @Test
    void uploadAppliesPortraitAndSquareFitPresentationByDefault() throws IOException {
        for (int[] dimensions : List.of(new int[] {900, 1600}, new int[] {1200, 1200})) {
            AuraApiConfig config = tokenConfig();
            FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> switch (request.uri().getPath()) {
                case "/v5/frames.json" -> json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
                case "/v5/frames/frame-1/select_asset.json" -> json(200, "{\"number_failed\":0}");
                case "/v5/assets/batch_update.json" -> json(
                        200,
                        "{\"successes\":[{\"local_identifier\":\""
                                + LOCAL_IDENTIFIER
                                + "\",\"id\":\"sink-123\"}]}");
                case "/v5/assets/crop.json" -> json(200, "{\"asset\":{\"id\":\"sink-123\"}}");
                default -> throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
            });
            AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

            UploadOutcome outcome =
                    adapter.upload(uploadRequest(dimensions[0], dimensions[1]));

            assertEquals(ItemStatus.UPLOADED, outcome.status());
            assertEquals(4, httpClient.requests.size());
            JsonNode batchUpdateBody = objectMapper.readTree(httpClient.requests.get(2).body());
            assertEquals("portrait", batchUpdateBody.at("/assets/0/orientation").asString());
            JsonNode body = objectMapper.readTree(httpClient.requests.get(3).body());
            String expectedFit = "0.0000,0.0000,1.0000,1.0000";
            assertEquals(expectedFit, body.get("user_landscape_rect").asString());
            assertEquals(expectedFit, body.get("user_landscape_16_10_rect").asString());
            assertEquals(expectedFit, body.get("user_portrait_rect").asString());
            assertEquals(expectedFit, body.get("user_portrait_4_5_rect").asString());
        }
    }

    @Test
    void presentationModesAreConfigurablePerOrientation() throws IOException {
        AuraApiConfig config = configWithPresentation(PresentationMode.FIT, PresentationMode.CROP);

        JsonNode landscapeBody = cropBodyFor(config, 1600, 900);
        String expectedFit = "0.0000,0.0000,1.0000,1.0000";
        assertEquals(expectedFit, landscapeBody.get("user_landscape_rect").asString());
        assertEquals(expectedFit, landscapeBody.get("user_portrait_rect").asString());

        JsonNode portraitBody = cropBodyFor(config, 900, 1600);
        String expectedCrop = "0.0000,0.2891,1.0000,0.4219";
        assertEquals(expectedCrop, portraitBody.get("user_landscape_rect").asString());
        assertEquals(expectedCrop, portraitBody.get("user_portrait_rect").asString());
        assertEquals(expectedCrop, portraitBody.get("user_landscape_16_10_rect").asString());
        assertEquals(expectedCrop, portraitBody.get("user_portrait_4_5_rect").asString());
    }

    @Test
    void presentationFailureUsesSameRetryableAndPermanentClassificationAsUpload() {
        AuraApiConfig config = tokenConfig();
        for (int status : List.of(429, 500, 503)) {
            FakeAuraHttpClient httpClient = cropFailureClient(json(status, "{\"error\":\"crop failed token-secret\"}"));
            FakeS3Uploader s3Uploader = new FakeS3Uploader();
            AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

            UploadOutcome outcome = adapter.upload(uploadRequest(1600, 900));

            assertEquals(ItemStatus.FAILED, outcome.status(), "HTTP " + status);
            assertNull(outcome.sinkAssetId());
            assertTrue(outcome.retryable(), "HTTP " + status);
            assertEquals(1, outcome.attempts());
            assertTrue(outcome.error().contains("HTTP " + status), outcome.error());
            assertFalse(outcome.error().contains("token-secret"), outcome.error());
            assertEquals(4, httpClient.requests.size());
            assertEquals(1, s3Uploader.requests.size());
        }

        for (int status : List.of(400, 401, 404)) {
            FakeAuraHttpClient httpClient = cropFailureClient(json(status, "{\"error\":\"crop rejected\"}"));
            AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

            UploadOutcome outcome = adapter.upload(uploadRequest(1600, 900));

            assertEquals(ItemStatus.FAILED, outcome.status(), "HTTP " + status);
            assertNull(outcome.sinkAssetId());
            assertFalse(outcome.retryable(), "HTTP " + status);
            assertTrue(outcome.error().contains("HTTP " + status), outcome.error());
            assertEquals(4, httpClient.requests.size());
        }

        FakeAuraHttpClient networkFailure = cropFailureClient(request -> {
            throw new IllegalStateException("connection reset during crop");
        });
        UploadOutcome networkOutcome =
                new AuraApiUploadAdapter(config, networkFailure, new FakeS3Uploader()).upload(uploadRequest(1600, 900));
        assertEquals(ItemStatus.FAILED, networkOutcome.status());
        assertTrue(networkOutcome.retryable());
        assertTrue(networkOutcome.error().contains("connection reset"), networkOutcome.error());
        assertEquals(4, networkFailure.requests.size());

        FakeAuraHttpClient errorEnvelope =
                cropFailureClient(json(200, "{\"error\":\"crop rejected by server\"}"));
        UploadOutcome errorOutcome =
                new AuraApiUploadAdapter(config, errorEnvelope, new FakeS3Uploader()).upload(uploadRequest(1600, 900));
        assertEquals(ItemStatus.FAILED, errorOutcome.status());
        assertFalse(errorOutcome.retryable());
        assertTrue(errorOutcome.error().contains("crop rejected by server"), errorOutcome.error());
    }

    @Test
    void rejectsUnsafeOrMissingFrameConfigurationBeforeAnyUpload() {
        for (Runnable invalidConfig : List.<Runnable>of(
                () -> configWith("frame-1", Set.of(), "user-1", "token-secret", false, null, null),
                () -> configWith("", Set.of("frame-1"), "user-1", "token-secret", false, null, null),
                () -> configWith(null, Set.of("frame-1"), "user-1", "token-secret", false, null, null),
                () -> configWith(
                        "frame-1", Set.of("other-frame"), "user-1", "token-secret", false, null, null))) {
            assertThrows(IllegalArgumentException.class, invalidConfig::run);
        }

        IllegalArgumentException loginMissingSecrets = assertThrows(
                IllegalArgumentException.class,
                () -> configWith("frame-1", Set.of("frame-1"), null, null, true, null, null));
        assertTrue(loginMissingSecrets.getMessage().contains("AURA_EMAIL"), loginMissingSecrets.getMessage());

        IllegalArgumentException tokenMissing = assertThrows(
                IllegalArgumentException.class,
                () -> configWith("frame-1", Set.of("frame-1"), null, null, false, null, null));
        assertTrue(tokenMissing.getMessage().contains("AURA_AUTH_TOKEN"), tokenMissing.getMessage());
    }

    @Test
    void refusesWhenConfiguredFrameIsMissingFromFramesResponse() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(
                request -> json(200, "{\"frames\":[{\"id\":\"someone-elses-frame\"}]}"));
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.FAILED, outcome.status());
        assertNull(outcome.sinkAssetId());
        assertEquals(1, outcome.attempts());
        assertTrue(outcome.error().contains("frame"), outcome.error());
        assertEquals(1, httpClient.requests.size());
        assertTrue(s3Uploader.requests.isEmpty());
    }

    @Test
    void loginEnabledUsesFreshTokenCachesItAndReusesCacheWithoutLoggingSecrets() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path cacheFile = stateDir.resolve("aura-token.json");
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
        AtomicInteger loginCalls = new AtomicInteger();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.endsWith("/login.json")) {
                loginCalls.incrementAndGet();
                return json(
                        200,
                        "{\"result\":{\"current_user\":{"
                                + "\"id\":\"user-login\",\"auth_token\":\"login-token-secret\"}}}");
            }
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
            if (path.endsWith("/assets/crop.json")) {
                return json(200, "{\"asset\":{\"id\":\"sink-123\"}}");
            }
            throw new AssertionError("Unexpected request: " + request.uri());
        });
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.UPLOADED, outcome.status());
        assertEquals(1, loginCalls.get());
        AuraHttpRequest login = httpClient.requests.get(0);
        assertEquals("POST", login.method());
        assertEquals("https://api.pushd.com/v5/login.json", login.uri().toString());
        JsonNode loginBody = objectMapper.readTree(login.body());
        assertEquals("operator@example.test", loginBody.at("/user/email").asString());
        assertEquals("pw-secret-123", loginBody.at("/user/password").asString());
        assertFalse(login.headers().containsKey("x-token-auth"));
        for (AuraHttpRequest request : httpClient.requests.subList(1, httpClient.requests.size())) {
            assertEquals("user-login", request.headers().get("x-user-id"));
            assertEquals("login-token-secret", request.headers().get("x-token-auth"));
        }
        assertTrue(Files.isRegularFile(cacheFile));
        JsonNode cache = objectMapper.readTree(cacheFile.toFile());
        assertEquals("user-login", cache.get("userId").asString());
        assertEquals("login-token-secret", cache.get("authToken").asString());
        try (var files = Files.list(stateDir)) {
            assertEquals(List.of(cacheFile), files.toList());
        }
        assertFalse(outcome.toString().contains("pw-secret-123"));
        assertFalse(outcome.toString().contains("login-token-secret"));

        int requestsAfterFirstUpload = httpClient.requests.size();
        AuraApiUploadAdapter secondAdapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);
        UploadOutcome secondOutcome = secondAdapter.upload(uploadRequest());

        assertEquals(ItemStatus.UPLOADED, secondOutcome.status());
        assertEquals(1, loginCalls.get());
        AuraHttpRequest secondFrames = httpClient.requests.get(requestsAfterFirstUpload);
        assertEquals("user-login", secondFrames.headers().get("x-user-id"));
        assertEquals("login-token-secret", secondFrames.headers().get("x-token-auth"));
    }

    @Test
    void loginEnabledInvalidatesStaleCachedTokenOn401SoNextRunRenews() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path cacheFile = stateDir.resolve("aura-token.json");
        Files.createDirectories(stateDir);
        Files.writeString(cacheFile, "{\"userId\":\"user-old\",\"authToken\":\"old-token\"}");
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
        AtomicInteger loginCalls = new AtomicInteger();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.endsWith("/login.json")) {
                loginCalls.incrementAndGet();
                return json(
                        200,
                        "{\"result\":{\"current_user\":{"
                                + "\"id\":\"user-new\",\"auth_token\":\"new-token\"}}}");
            }
            if (path.endsWith("/frames.json")) {
                if (!"new-token".equals(request.headers().get("x-token-auth"))) {
                    return json(401, "{\"error\":\"expired\"}");
                }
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
            if (path.endsWith("/assets/crop.json")) {
                return json(200, "{\"asset\":{\"id\":\"sink-123\"}}");
            }
            throw new AssertionError("Unexpected request: " + request.uri());
        });
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        AuraApiUploadAdapter firstAdapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome firstOutcome = firstAdapter.upload(uploadRequest());

        assertEquals(ItemStatus.FAILED, firstOutcome.status());
        assertTrue(firstOutcome.error().contains("401"), firstOutcome.error());
        assertEquals(1, httpClient.requests.size());
        assertEquals(0, loginCalls.get());
        assertFalse(Files.exists(cacheFile));

        AuraApiUploadAdapter secondAdapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);
        UploadOutcome secondOutcome = secondAdapter.upload(uploadRequest());

        assertEquals(ItemStatus.UPLOADED, secondOutcome.status());
        assertEquals(1, loginCalls.get());
        JsonNode newCache = objectMapper.readTree(cacheFile.toFile());
        assertEquals("new-token", newCache.get("authToken").asString());
    }

    @Test
    void loginFailureReturnsClearErrorWithoutCachingOrLeakingPassword() throws IOException {
        Path stateDir = tempDir.resolve("state");
        Path cacheFile = stateDir.resolve("aura-token.json");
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
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(
                request -> json(401, "{\"error\":\"bad password pw-secret-123\"}"));
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.FAILED, outcome.status());
        assertEquals(1, httpClient.requests.size());
        assertTrue(s3Uploader.requests.isEmpty());
        assertTrue(outcome.error().contains("401"), outcome.error());
        assertFalse(outcome.error().contains("pw-secret-123"), outcome.error());
        assertFalse(Files.exists(cacheFile));
    }

    @Test
    void authenticationFailureReturnsClearErrorWithoutRetryOrSecretLeak() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(
                request -> json(401, "{\"error\":\"bad token token-secret\"}"));
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.FAILED, outcome.status());
        assertNull(outcome.sinkAssetId());
        assertEquals(1, outcome.attempts());
        assertEquals(1, httpClient.requests.size());
        assertTrue(s3Uploader.requests.isEmpty());
        assertTrue(outcome.error().contains("401"), outcome.error());
        assertTrue(outcome.error().toLowerCase().contains("authentication"), outcome.error());
        assertFalse(outcome.error().contains("token-secret"), outcome.error());
    }

    @Test
    void redactsSecretsFromApiErrorMessages() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(
                request -> json(500, "{\"error\":\"upstream rejected token-secret\"}"));
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.FAILED, outcome.status());
        assertTrue(outcome.error().contains("HTTP 500"), outcome.error());
        assertFalse(outcome.error().contains("token-secret"), outcome.error());
        assertTrue(outcome.error().contains("REDACTED"), outcome.error());
        assertTrue(outcome.retryable());
        assertEquals(1, httpClient.requests.size());
    }

    @Test
    void classifiesRateLimitServerAndNetworkErrorsAsRetryableBut401AsPermanent() {
        AuraApiConfig config = tokenConfig();

        for (int status : List.of(429, 503, 500)) {
            FakeAuraHttpClient httpClient = new FakeAuraHttpClient(
                    request -> json(status, "{\"error\":\"temporary upstream failure\"}"));
            AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

            UploadOutcome outcome = adapter.upload(uploadRequest());

            assertEquals(ItemStatus.FAILED, outcome.status(), "HTTP " + status);
            assertTrue(outcome.retryable(), "HTTP " + status);
            assertTrue(outcome.error().contains(String.valueOf(status)), outcome.error());
            assertEquals(1, httpClient.requests.size());
        }

        FakeAuraHttpClient unauthorized = new FakeAuraHttpClient(
                request -> json(401, "{\"error\":\"bad token token-secret\"}"));
        UploadOutcome unauthorizedOutcome =
                new AuraApiUploadAdapter(config, unauthorized, new FakeS3Uploader()).upload(uploadRequest());
        assertEquals(ItemStatus.FAILED, unauthorizedOutcome.status());
        assertFalse(unauthorizedOutcome.retryable());

        FakeAuraHttpClient networkFailure = new FakeAuraHttpClient(request -> {
            throw new IllegalStateException("connection reset");
        });
        UploadOutcome networkOutcome =
                new AuraApiUploadAdapter(config, networkFailure, new FakeS3Uploader()).upload(uploadRequest());
        assertEquals(ItemStatus.FAILED, networkOutcome.status());
        assertTrue(networkOutcome.retryable());
        assertTrue(networkOutcome.error().contains("connection reset"), networkOutcome.error());
    }

    @Test
    void selectAssetFailureReturnsFailedOutcomeWithoutS3Upload() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            if (request.uri().getPath().endsWith("/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            return json(200, "{\"number_failed\":1}");
        });
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.FAILED, outcome.status());
        assertTrue(outcome.error().contains("select_asset"), outcome.error());
        assertEquals(2, httpClient.requests.size());
        assertTrue(s3Uploader.requests.isEmpty());
    }

    @Test
    void s3UploadFailureReturnsFailedOutcomeWithoutBatchUpdate() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            if (request.uri().getPath().endsWith("/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            return json(200, "{\"number_failed\":0}");
        });
        FakeS3Uploader s3Uploader = new FakeS3Uploader();
        s3Uploader.failure = new IllegalStateException("S3 upload failed for token-secret");
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.FAILED, outcome.status());
        assertTrue(outcome.error().contains("S3 upload failed"), outcome.error());
        assertFalse(outcome.error().contains("token-secret"), outcome.error());
        assertEquals(2, httpClient.requests.size());
    }

    @Test
    void batchUpdateErrorsAndMissingSinkAssetIdReturnFailedOutcome() {
        AuraApiConfig config = tokenConfig();
        for (String body : List.of(
                "{\"error\":\"batch rejected\"}",
                "{\"ids\":[],\"successes\":[]}",
                "{\"successes\":[{\"local_identifier\":\""
                        + LOCAL_IDENTIFIER
                        + "\",\"error\":\"bad asset\"}]}")) {
            FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
                if (request.uri().getPath().endsWith("/frames.json")) {
                    return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
                }
                if (request.uri().getPath().endsWith("/select_asset.json")) {
                    return json(200, "{\"number_failed\":0}");
                }
                return json(200, body);
            });
            FakeS3Uploader s3Uploader = new FakeS3Uploader();
            AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, s3Uploader);

            UploadOutcome outcome = adapter.upload(uploadRequest());

            assertEquals(ItemStatus.FAILED, outcome.status(), body);
            assertNull(outcome.sinkAssetId());
            assertEquals(3, httpClient.requests.size());
            assertEquals(1, s3Uploader.requests.size());
        }
    }

    @Test
    void batchUpdateMatchesSinkAssetIdByLocalIdentifierWhenMultipleSuccesses() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.endsWith("/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.endsWith("/select_asset.json")) {
                return json(200, "{\"number_failed\":0}");
            }
            return json(
                    200,
                    "{\"ids\":[\"sink-other\",\"sink-123\"],\"successes\":["
                            + "{\"local_identifier\":\"other-local\",\"id\":\"sink-other\"},"
                            + "{\"local_identifier\":\""
                            + LOCAL_IDENTIFIER
                            + "\",\"id\":\"sink-123\"}]}");
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.UPLOADED, outcome.status());
        assertEquals("sink-123", outcome.sinkAssetId());
    }

    @Test
    void batchUpdateSkippedEntryReturnsSkippedOutcomeWithSinkAssetId() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.endsWith("/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.endsWith("/select_asset.json")) {
                return json(200, "{\"number_failed\":0}");
            }
            return json(
                    200,
                    "{\"successes\":[{\"local_identifier\":\""
                            + LOCAL_IDENTIFIER
                            + "\",\"id\":\"sink-skip\",\"status\":\"skipped\","
                            + "\"reason\":\"already current\"}]}");
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());

        UploadOutcome outcome = adapter.upload(uploadRequest());

        assertEquals(ItemStatus.SKIPPED, outcome.status());
        assertEquals("sink-skip", outcome.sinkAssetId());
        assertEquals("already current", outcome.error());
        assertEquals(1, outcome.attempts());
    }

    @Test
    void missingCapturedAtFailsBeforeCallingApi() {
        AuraApiConfig config = tokenConfig();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(
                request -> {
                    throw new AssertionError("HTTP must not be called without capturedAt");
                });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());
        ManifestItem item = new ManifestItem(
                "asset-a",
                "asset-a.jpg",
                "batches/batch-1/asset-a.jpg",
                "sha",
                null,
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
        UploadRequest request = new UploadRequest(
                manifest,
                item,
                LOCAL_IDENTIFIER,
                new PreparedImage(IMAGE_BYTES, "image/jpeg", 1600, 1200));

        UploadOutcome outcome = adapter.upload(request);

        assertEquals(ItemStatus.FAILED, outcome.status());
        assertTrue(outcome.error().toLowerCase().contains("capturedat"), outcome.error());
    }

    @Test
    void cleanupRemovesOnlyRequestedAssetsThroughRemoveAssetEndpointWithAuthHeaders() {
        AuraApiConfig config = tokenConfig();
        List<String> attemptedSinkIds = new ArrayList<>();
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> {
            String path = request.uri().getPath();
            if (path.equals("/v5/frames.json")) {
                return json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            }
            if (path.equals("/v5/frames/frame-1/remove_asset.json")) {
                try {
                    JsonNode body = objectMapper.readTree(request.body());
                    attemptedSinkIds.add(body.at("/assets/0/asset_id").asString());
                } catch (RuntimeException failure) {
                    throw failure;
                }
                return json(200, "{\"number_failed\":0}");
            }
            throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());
        CleanupRequest cleanupRequest = new CleanupRequest("aura", Set.of("sink-2", "sink-1"));

        CleanupOutcome outcome = adapter.cleanup(cleanupRequest);

        assertTrue(outcome.success());
        assertEquals(Set.of("sink-1", "sink-2"), outcome.removedSinkAssetIds());
        assertTrue(outcome.failedSinkAssetIds().isEmpty());
        assertNull(outcome.error());
        assertEquals(List.of("sink-1", "sink-2"), attemptedSinkIds);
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

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest("aura", Set.of()));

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

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest("aura", Set.of("sink-1", "sink-2")));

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

        CleanupOutcome outcome = adapter.cleanup(new CleanupRequest("aura", Set.of("sink-1")));

        assertFalse(outcome.success());
        assertTrue(outcome.removedSinkAssetIds().isEmpty());
        assertEquals(Set.of("sink-1"), outcome.failedSinkAssetIds());
        assertTrue(outcome.error().contains("401"), outcome.error());
        assertFalse(outcome.error().contains("token-secret"), outcome.error());
        assertEquals(2, httpClient.requests.size());
    }

    private FakeAuraHttpClient cropFailureClient(AuraHttpResponse cropResponse) {
        return cropFailureClient(request -> cropResponse);
    }

    private FakeAuraHttpClient cropFailureClient(
            Function<AuraHttpRequest, AuraHttpResponse> cropHandler) {
        return new FakeAuraHttpClient(request -> switch (request.uri().getPath()) {
            case "/v5/frames.json" -> json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            case "/v5/frames/frame-1/select_asset.json" -> json(200, "{\"number_failed\":0}");
            case "/v5/assets/batch_update.json" -> json(
                    200,
                    "{\"successes\":[{\"local_identifier\":\""
                            + LOCAL_IDENTIFIER
                            + "\",\"id\":\"sink-123\"}]}");
            case "/v5/assets/crop.json" -> cropHandler.apply(request);
            default -> throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
    }

    private JsonNode cropBodyFor(AuraApiConfig config, int width, int height) throws IOException {
        FakeAuraHttpClient httpClient = new FakeAuraHttpClient(request -> switch (request.uri().getPath()) {
            case "/v5/frames.json" -> json(200, "{\"frames\":[{\"id\":\"frame-1\"}]}");
            case "/v5/frames/frame-1/select_asset.json" -> json(200, "{\"number_failed\":0}");
            case "/v5/assets/batch_update.json" -> json(
                    200,
                    "{\"successes\":[{\"local_identifier\":\""
                            + LOCAL_IDENTIFIER
                            + "\",\"id\":\"sink-123\"}]}");
            case "/v5/assets/crop.json" -> json(200, "{\"asset\":{\"id\":\"sink-123\"}}");
            default -> throw new AssertionError("Unexpected request: " + request.method() + " " + request.uri());
        });
        AuraApiUploadAdapter adapter = new AuraApiUploadAdapter(config, httpClient, new FakeS3Uploader());
        UploadOutcome outcome = adapter.upload(uploadRequest(width, height));
        assertEquals(ItemStatus.UPLOADED, outcome.status());
        assertEquals(4, httpClient.requests.size());
        return objectMapper.readTree(httpClient.requests.get(3).body());
    }

    private AuraApiConfig configWithPresentation(
            PresentationMode landscape, PresentationMode portrait) {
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
                "images.senseapp.co",
                landscape,
                portrait);
    }

    private UploadRequest uploadRequest() {
        return uploadRequest(1600, 1200);
    }

    private UploadRequest uploadRequest(int width, int height) {
        ManifestItem item = new ManifestItem(
                "asset-a",
                "asset-a.jpg",
                "batches/batch-1/asset-a.jpg",
                "sha",
                CAPTURED_AT,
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
        return configWith("frame-1", Set.of("frame-1"), "user-1", "token-secret", false, null, null);
    }

    private AuraApiConfig configWith(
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

        private final List<AuraHttpRequest> requests = new ArrayList<>();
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

        private final List<AuraS3UploadRequest> requests = new ArrayList<>();
        private RuntimeException failure;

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
