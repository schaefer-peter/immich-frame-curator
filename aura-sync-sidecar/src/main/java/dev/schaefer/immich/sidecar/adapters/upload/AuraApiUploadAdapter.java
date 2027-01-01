package dev.schaefer.immich.sidecar.adapters.upload;

import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.manifest.Manifest;
import dev.schaefer.immich.manifest.ManifestItem;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraApiConfig;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraApiException;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpClient;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpRequest;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraHttpResponse;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3UploadRequest;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3UploadResult;
import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraS3Uploader;
import dev.schaefer.immich.sidecar.adapters.fs.AtomicFiles;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import dev.schaefer.immich.sidecar.domain.PresentationMode;
import dev.schaefer.immich.sidecar.ports.CleanupOutcome;
import dev.schaefer.immich.sidecar.ports.CleanupRequest;
import dev.schaefer.immich.sidecar.ports.UploadOutcome;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import dev.schaefer.immich.sidecar.ports.UploadRequest;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Upload adapter for Aura's unofficial app API. Kept thin: HTTP and S3/Cognito transport live
 * behind {@link AuraHttpClient} and {@link AuraS3Uploader} seams so tests use fakes only.
 */
public final class AuraApiUploadAdapter implements UploadPort {

    public static final String NAME = "aura-api";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String DEFAULT_USER_AGENT = "AuraFrames/1.0 com.pushd.client";
    private static final String DATA_UTI_JPEG = "public.jpeg";
    private static final double ASPEN_FRAME_ASPECT_RATIO = 4.0 / 3.0;
    private static final DateTimeFormatter TAKEN_AT_FORMAT = DateTimeFormatter
            .ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private final AuraApiConfig config;
    private final AuraHttpClient httpClient;
    private final AuraS3Uploader s3Uploader;

    public AuraApiUploadAdapter(
            AuraApiConfig config,
            AuraHttpClient httpClient,
            AuraS3Uploader s3Uploader) {
        this.config = Objects.requireNonNull(config, "config");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.s3Uploader = Objects.requireNonNull(s3Uploader, "s3Uploader");
    }

    @Override
    public String adapterName() {
        return NAME;
    }

    @Override
    public UploadOutcome upload(UploadRequest request) {
        Objects.requireNonNull(request, "request");
        try {
            PreparedImage image = request.image();
            if (!"image/jpeg".equals(image.contentType())) {
                throw new AuraApiException(
                        "Aura API adapter requires an image/jpeg prepared image, got: " + image.contentType());
            }
            ManifestItem item = request.item();
            Instant capturedAt = item.capturedAt();
            if (capturedAt == null) {
                throw new AuraApiException("Manifest item capturedAt is required for Aura taken_at");
            }
            Session session = resolveSession();
            ensureFrameAllowed(session);
            selectAsset(session, request.localIdentifier());
            String key = uploadToS3(image);
            UploadOutcome outcome = batchUpdate(session, request, image, capturedAt, key);
            if (outcome.status() != ItemStatus.FAILED
                    && outcome.sinkAssetId() != null
                    && !outcome.sinkAssetId().isBlank()) {
                applyPresentation(session, outcome.sinkAssetId(), request.localIdentifier(), image);
            }
            return outcome;
        } catch (RuntimeException failure) {
            String message = sanitize(errorMessage(failure));
            if (failure instanceof AuraApiException apiFailure && apiFailure.retryable()) {
                return UploadOutcome.retryableFailure(message, 1);
            }
            return UploadOutcome.failed(message);
        }
    }

    @Override
    public CleanupOutcome cleanup(CleanupRequest request) {
        Objects.requireNonNull(request, "request");
        List<String> sinkAssetIds = request.sinkAssetIds().stream()
                .filter(id -> id != null && !id.isBlank())
                .sorted()
                .toList();
        if (sinkAssetIds.isEmpty()) {
            return CleanupOutcome.success(Set.of());
        }
        if (!Manifest.SINK_ID.equals(request.sinkId())) {
            return CleanupOutcome.failure(
                    "Unsupported sinkId for Aura cleanup: " + request.sinkId(),
                    Set.of(),
                    Set.copyOf(sinkAssetIds));
        }
        try {
            Session session = resolveSession();
            ensureFrameAllowed(session);
            Set<String> removed = new LinkedHashSet<>();
            Set<String> failed = new LinkedHashSet<>();
            String firstError = null;
            for (int index = 0; index < sinkAssetIds.size(); index++) {
                String sinkAssetId = sinkAssetIds.get(index);
                try {
                    removeAsset(session, sinkAssetId);
                    removed.add(sinkAssetId);
                } catch (RuntimeException failure) {
                    if (firstError == null) {
                        firstError = sanitize(errorMessage(failure));
                    }
                    for (String remaining : sinkAssetIds.subList(index, sinkAssetIds.size())) {
                        failed.add(remaining);
                    }
                    break;
                }
            }
            if (failed.isEmpty()) {
                return CleanupOutcome.success(removed);
            }
            return CleanupOutcome.failure(
                    firstError == null ? "Aura remove_asset failed" : firstError,
                    removed,
                    failed);
        } catch (RuntimeException failure) {
            return CleanupOutcome.failure(
                    sanitize(errorMessage(failure)),
                    Set.of(),
                    Set.copyOf(sinkAssetIds));
        }
    }

    private void removeAsset(Session session, String sinkAssetId) {
        Map<String, Object> asset = new LinkedHashMap<>();
        asset.put("asset_id", sinkAssetId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assets", List.of(asset));
        String path = "/frames/" + encodePathSegment(config.frameId()) + "/remove_asset.json";
        AuraHttpResponse response = send(session, "POST", path, toJson(body));
        JsonNode root = requireJsonSuccess(response, "Aura remove_asset");
        JsonNode numberFailed = findField(root, "number_failed");
        if (numberFailed != null && numberFailed.isNumber() && numberFailed.asInt() > 0) {
            String message = errorText(findField(root, "error"));
            throw new AuraApiException("Aura remove_asset reported failures: number_failed="
                    + numberFailed.asInt()
                    + (message == null ? "" : ": " + message));
        }
    }

    private Session resolveSession() {
        if (config.loginEnabled()) {
            Session cached = loadCachedSession();
            if (cached != null) {
                return cached;
            }
            return login();
        }
        return new Session(config.userId(), config.authToken());
    }

    private Session login() {
        String deviceId = UUID.randomUUID().toString();
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("email", config.email());
        user.put("password", config.password());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user", user);
        body.put("locale", "en-US");
        body.put("app_identifier", "com.pushd.client");
        body.put("identifier_for_vendor", deviceId);
        body.put("client_device_id", deviceId);
        AuraHttpResponse response = sendUnauthenticated("POST", "/login.json", toJson(body));
        JsonNode root = requireJsonSuccess(response, "Aura login");
        JsonNode currentUser = findCurrentUser(root);
        String userId = textValue(currentUser, "id", "user_id");
        String authToken = textValue(currentUser, "auth_token", "token");
        if (userId == null || authToken == null) {
            throw new AuraApiException("Aura login response did not include a user ID and auth token");
        }
        Session session = new Session(userId, authToken);
        saveCachedSession(session);
        return session;
    }

    private JsonNode findCurrentUser(JsonNode root) {
        JsonNode direct = root.get("current_user");
        if (direct != null && direct.isObject()) {
            return direct;
        }
        JsonNode result = root.get("result");
        if (result != null && result.isObject()) {
            JsonNode nested = result.get("current_user");
            if (nested != null && nested.isObject()) {
                return nested;
            }
            return result;
        }
        return root;
    }

    private Session loadCachedSession() {
        Path cacheFile = config.tokenCacheFile();
        if (!Files.isRegularFile(cacheFile)) {
            return null;
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(cacheFile.toFile());
            String userId = textValue(root, "userId", "user_id");
            String authToken = textValue(root, "authToken", "auth_token");
            if (userId != null && authToken != null) {
                return new Session(userId, authToken);
            }
        } catch (RuntimeException ignored) {
            // Corrupt or unreadable cache is renewed through login; never log cache contents.
        }
        return null;
    }

    private void saveCachedSession(Session session) {
        Map<String, Object> cache = new LinkedHashMap<>();
        cache.put("schemaVersion", 1);
        cache.put("userId", session.userId());
        cache.put("authToken", session.authToken());
        try {
            AtomicFiles.writeJson(config.tokenCacheFile(), cache, OBJECT_MAPPER);
        } catch (IOException failure) {
            throw new AuraApiException(
                    "Failed to write Aura token cache file: " + config.tokenCacheFile().getFileName());
        }
    }

    private void ensureFrameAllowed(Session session) {
        AuraHttpResponse response = send(session, "GET", "/frames.json", null);
        JsonNode root = requireJsonSuccess(response, "Aura frame selection");
        List<String> frameIds = new ArrayList<>();
        JsonNode frames = root.get("frames");
        if (frames == null) {
            JsonNode result = root.get("result");
            if (result != null && result.isObject()) {
                frames = result.get("frames");
            }
        }
        if (frames != null && frames.isArray()) {
            for (JsonNode frame : frames) {
                String id = textValue(frame, "id", "frame_id");
                if (id != null) {
                    frameIds.add(id);
                }
            }
        }
        if (!frameIds.contains(config.frameId())) {
            throw new AuraApiException(
                    "Configured Aura frame ID was not found in /frames.json; refusing to upload");
        }
    }

    private void selectAsset(Session session, String localIdentifier) {
        Map<String, Object> asset = new LinkedHashMap<>();
        asset.put("asset_local_identifier", localIdentifier);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assets", List.of(asset));
        String path = "/frames/" + encodePathSegment(config.frameId()) + "/select_asset.json";
        AuraHttpResponse response = send(session, "POST", path, toJson(body));
        JsonNode root = requireJsonSuccess(response, "Aura select_asset");
        JsonNode numberFailed = findField(root, "number_failed");
        if (numberFailed != null && numberFailed.isNumber() && numberFailed.asInt() > 0) {
            throw new AuraApiException(
                    "Aura select_asset reported failures: number_failed=" + numberFailed.asInt());
        }
    }

    private String uploadToS3(PreparedImage image) {
        String key = UUID.randomUUID() + extensionFor(image.contentType());
        AuraS3UploadResult result = s3Uploader.upload(new AuraS3UploadRequest(
                config.s3Bucket(),
                config.cognitoRegion(),
                config.cognitoIdentityPoolId(),
                key,
                image.bytes(),
                image.contentType()));
        if (result == null) {
            throw new AuraApiException("Aura S3 upload returned no result");
        }
        return result.key();
    }

    private UploadOutcome batchUpdate(
            Session session,
            UploadRequest request,
            PreparedImage image,
            Instant capturedAt,
            String key) {
        String takenAt = TAKEN_AT_FORMAT.format(capturedAt);
        Map<String, Object> asset = new LinkedHashMap<>();
        asset.put("data_uti", DATA_UTI_JPEG);
        asset.put("favorite", false);
        asset.put("file_name", key);
        asset.put("height", image.height());
        asset.put("width", image.width());
        asset.put("local_identifier", request.localIdentifier());
        asset.put("location", null);
        asset.put("md5_hash", md5Base64(image.bytes()));
        asset.put("modified_at", takenAt);
        asset.put("orientation", isLandscape(image) ? "landscape" : "portrait");
        asset.put("selected", true);
        asset.put("taken_at", takenAt);
        asset.put("upload_priority", 0);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("assets", List.of(asset));
        AuraHttpResponse response = send(session, "PUT", "/assets/batch_update.json", toJson(body));
        JsonNode root = requireJsonSuccess(response, "Aura batch_update");
        JsonNode numberFailed = findField(root, "number_failed");
        if (numberFailed != null && numberFailed.isNumber() && numberFailed.asInt() > 0) {
            throw new AuraApiException(
                    "Aura batch_update reported failures: number_failed=" + numberFailed.asInt());
        }
        return parseBatchUpdateOutcome(root, request.localIdentifier());
    }

    private void applyPresentation(
            Session session,
            String sinkAssetId,
            String localIdentifier,
            PreparedImage image) {
        PresentationMode mode = isLandscape(image)
                ? config.landscapePresentation()
                : config.portraitPresentation();
        String rect = mode == PresentationMode.CROP
                ? centeredCropRect(image.width(), image.height(), ASPEN_FRAME_ASPECT_RATIO)
                : fullImageRect();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", sinkAssetId);
        body.put("local_identifier", localIdentifier);
        body.put("user_id", session.userId());
        body.put("rotation_cw", 0);
        body.put("user_landscape_16_10_rect", rect);
        body.put("user_landscape_rect", rect);
        body.put("user_portrait_4_5_rect", rect);
        body.put("user_portrait_rect", rect);
        String path = "/assets/crop.json";
        AuraHttpResponse response = send(session, "POST", path, toJson(body));
        requireJsonSuccess(response, "Aura crop");
    }

    /**
     * Rects are normalized "x,y,width,height" strings derived from the prepared image and the
     * Aspen 4:3 panel aspect ratio; the exact wire encoding is an assumption until the manual
     * Aura spike confirms it.
     */
    private static String centeredCropRect(int width, int height, double targetAspect) {
        if (width <= 0 || height <= 0) {
            return fullImageRect();
        }
        double imageAspect = (double) width / height;
        double cropX;
        double cropY;
        double cropWidth;
        double cropHeight;
        if (imageAspect > targetAspect) {
            cropWidth = height * targetAspect;
            cropHeight = height;
            cropX = (width - cropWidth) / 2.0;
            cropY = 0.0;
        } else {
            cropWidth = width;
            cropHeight = width / targetAspect;
            cropX = 0.0;
            cropY = (height - cropHeight) / 2.0;
        }
        return normalizeRect(cropX, cropY, cropWidth, cropHeight, width, height);
    }

    private static String fullImageRect() {
        return normalizedRect(0.0, 0.0, 1.0, 1.0);
    }

    private static String normalizeRect(
            double x, double y, double width, double height, int imageWidth, int imageHeight) {
        return normalizedRect(
                x / imageWidth,
                y / imageHeight,
                width / imageWidth,
                height / imageHeight);
    }

    private static String normalizedRect(double x, double y, double width, double height) {
        return String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", x, y, width, height);
    }

    private UploadOutcome parseBatchUpdateOutcome(JsonNode root, String localIdentifier) {
        for (String arrayName : List.of("successes", "assets")) {
            JsonNode entries = findField(root, arrayName);
            if (entries != null && entries.isArray()) {
                for (JsonNode entry : entries) {
                    String entryLocalId = textValue(entry, "local_identifier", "asset_local_identifier");
                    if (entryLocalId != null && !entryLocalId.equals(localIdentifier)) {
                        continue;
                    }
                    String entryError = textValue(entry, "error", "message");
                    if (entryError != null && textValue(entry, "id", "asset_id", "sink_asset_id") == null) {
                        throw new AuraApiException("Aura batch_update entry error: " + entryError);
                    }
                    String id = textValue(entry, "id", "asset_id", "sink_asset_id");
                    if (id != null) {
                        return outcomeForEntry(entry, id);
                    }
                }
            }
        }
        JsonNode ids = findField(root, "ids");
        if (ids != null && ids.isArray() && !ids.isEmpty()) {
            JsonNode first = ids.get(0);
            if (first != null && first.isString()) {
                return UploadOutcome.uploaded(first.asString());
            }
        }
        String direct = textValue(root, "id", "asset_id", "sink_asset_id");
        if (direct != null) {
            return UploadOutcome.uploaded(direct);
        }
        JsonNode result = root.get("result");
        if (result != null && result.isObject()) {
            String resultId = textValue(result, "id", "asset_id", "sink_asset_id");
            if (resultId != null) {
                return UploadOutcome.uploaded(resultId);
            }
        }
        throw new AuraApiException("Aura batch_update response did not contain a sink asset ID");
    }

    private UploadOutcome outcomeForEntry(JsonNode entry, String sinkAssetId) {
        String status = textValue(entry, "status", "result");
        JsonNode skippedNode = entry == null ? null : entry.get("skipped");
        boolean skipped = (status != null && "skipped".equalsIgnoreCase(status))
                || (skippedNode != null && skippedNode.isBoolean() && skippedNode.asBoolean());
        if (skipped) {
            String reason = textValue(entry, "reason", "message");
            return new UploadOutcome(
                    ItemStatus.SKIPPED,
                    sinkAssetId,
                    reason == null ? "Aura reported asset as skipped" : reason,
                    1);
        }
        String entryError = textValue(entry, "error");
        if (entryError != null) {
            throw new AuraApiException("Aura batch_update entry error: " + entryError);
        }
        return UploadOutcome.uploaded(sinkAssetId);
    }

    private AuraHttpResponse send(Session session, String method, String path, String body) {
        Map<String, String> headers = baseHeaders();
        headers.put("x-user-id", session.userId());
        headers.put("x-token-auth", session.authToken());
        return sendRequest(method, path, headers, body);
    }

    private AuraHttpResponse sendUnauthenticated(String method, String path, String body) {
        return sendRequest(method, path, baseHeaders(), body);
    }

    private Map<String, String> baseHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("accept", "application/json");
        headers.put("content-type", "application/json");
        headers.put("user-agent", DEFAULT_USER_AGENT);
        return headers;
    }

    private AuraHttpResponse sendRequest(
            String method, String path, Map<String, String> headers, String body) {
        URI uri = URI.create(config.apiBaseUrl() + path);
        try {
            return httpClient.send(new AuraHttpRequest(method, uri, headers, body));
        } catch (RuntimeException failure) {
            throw AuraApiException.retryable(
                    "Aura API request failed (" + method + " " + path + "): " + errorMessage(failure));
        }
    }

    private JsonNode requireJsonSuccess(AuraHttpResponse response, String operation) {
        if (response == null) {
            throw new AuraApiException(operation + " returned no response");
        }
        if (response.statusCode() == 401) {
            invalidateCachedLoginToken();
            throw new AuraApiException(
                    "Aura API authentication failed (HTTP 401) during " + operation
                            + "; check credentials or enable login; not retrying");
        }
        if (!response.isSuccessful()) {
            String message = responseErrorMessage(response.body());
            boolean retryable = response.statusCode() == 429
                    || (response.statusCode() >= 500 && response.statusCode() <= 599);
            throw new AuraApiException(
                    operation + " failed with HTTP " + response.statusCode()
                            + (message == null ? "" : ": " + message),
                    retryable);
        }
        JsonNode root;
        try {
            root = response.body().isBlank() ? OBJECT_MAPPER.createObjectNode()
                    : OBJECT_MAPPER.readTree(response.body());
        } catch (RuntimeException failure) {
            throw new AuraApiException(operation + " returned invalid JSON");
        }
        String error = errorText(findField(root, "error"));
        if (error != null) {
            throw new AuraApiException(operation + " returned error: " + error);
        }
        return root;
    }

    private void invalidateCachedLoginToken() {
        if (!config.loginEnabled()) {
            return;
        }
        try {
            Files.deleteIfExists(config.tokenCacheFile());
        } catch (IOException ignored) {
            // Best effort: the current run still fails clearly without retrying.
        }
    }

    private static String errorText(JsonNode error) {
        if (error == null || error.isNull()) {
            return null;
        }
        if (error.isString()) {
            String text = error.asString();
            return text.isBlank() ? null : text;
        }
        if (error.isObject()) {
            String message = textValue(error, "message", "error");
            if (message != null) {
                return message;
            }
        }
        return null;
    }

    private static JsonNode findField(JsonNode root, String field) {
        if (root == null || !root.isObject()) {
            return null;
        }
        JsonNode direct = root.get(field);
        if (direct != null) {
            return direct;
        }
        JsonNode result = root.get("result");
        if (result != null && result.isObject()) {
            return result.get(field);
        }
        return null;
    }

    private static String textValue(JsonNode node, String... fields) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && value.isString() && !value.asString().isBlank()) {
                return value.asString();
            }
        }
        return null;
    }

    private static String responseErrorMessage(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(body);
            String error = errorText(findField(root, "error"));
            if (error == null) {
                error = errorText(findField(root, "message"));
            }
            if (error != null) {
                return truncate(error);
            }
        } catch (RuntimeException ignored) {
            // Do not echo arbitrary response bodies in errors.
        }
        return null;
    }

    private static String truncate(String value) {
        String trimmed = value.strip();
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200) + "...";
    }

    private static String toJson(Object value) {
        return OBJECT_MAPPER.writeValueAsString(value);
    }

    private static String md5Base64(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            return Base64.getEncoder().encodeToString(digest.digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("MD5 is unavailable", failure);
        }
    }

    /**
     * Width strictly greater than height is landscape; square or taller prepared images are
     * treated as portrait (they should not be cropped to a narrow strip by default).
     */
    private static boolean isLandscape(PreparedImage image) {
        return image.width() > image.height();
    }

    private static String extensionFor(String contentType) {
        if ("image/jpeg".equals(contentType)) {
            return ".jpg";
        }
        return ".jpg";
    }

    private static String encodePathSegment(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String sanitize(String message) {
        if (message == null || message.isBlank()) {
            return "Aura API upload failed";
        }
        String sanitized = message;
        for (String secret : List.of(
                valueOrEmpty(config.authToken()),
                valueOrEmpty(config.password()),
                valueOrEmpty(config.email()),
                valueOrEmpty(config.userId()))) {
            if (!secret.isEmpty()) {
                sanitized = sanitized.replace(secret, "***REDACTED***");
            }
        }
        return sanitized;
    }

    private static String valueOrEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String errorMessage(RuntimeException failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }

    private static final class Session {

        private final String userId;
        private final String authToken;

        private Session(String userId, String authToken) {
            this.userId = userId;
            this.authToken = authToken;
        }

        private String userId() {
            return userId;
        }

        private String authToken() {
            return authToken;
        }
    }
}
