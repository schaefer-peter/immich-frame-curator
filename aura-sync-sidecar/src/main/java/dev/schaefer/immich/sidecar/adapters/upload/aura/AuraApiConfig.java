package dev.schaefer.immich.sidecar.adapters.upload.aura;

import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.domain.PresentationMode;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Resolved Aura API adapter settings. Intentionally not a record: its default toString must never
 * expose credentials.
 */
public final class AuraApiConfig {

    private final String apiBaseUrl;
    private final String frameId;
    private final Set<String> allowedFrameIds;
    private final String userId;
    private final String authToken;
    private final boolean loginEnabled;
    private final String email;
    private final String password;
    private final Path tokenCacheFile;
    private final String cognitoRegion;
    private final String cognitoIdentityPoolId;
    private final String s3Bucket;
    private final PresentationMode landscapePresentation;
    private final PresentationMode portraitPresentation;

    public AuraApiConfig(
            String apiBaseUrl,
            String frameId,
            Set<String> allowedFrameIds,
            String userId,
            String authToken,
            boolean loginEnabled,
            String email,
            String password,
            Path tokenCacheFile,
            String cognitoRegion,
            String cognitoIdentityPoolId,
            String s3Bucket) {
        this(
                apiBaseUrl,
                frameId,
                allowedFrameIds,
                userId,
                authToken,
                loginEnabled,
                email,
                password,
                tokenCacheFile,
                cognitoRegion,
                cognitoIdentityPoolId,
                s3Bucket,
                PresentationMode.CROP,
                PresentationMode.FIT);
    }

    public AuraApiConfig(
            String apiBaseUrl,
            String frameId,
            Set<String> allowedFrameIds,
            String userId,
            String authToken,
            boolean loginEnabled,
            String email,
            String password,
            Path tokenCacheFile,
            String cognitoRegion,
            String cognitoIdentityPoolId,
            String s3Bucket,
            PresentationMode landscapePresentation,
            PresentationMode portraitPresentation) {
        this.apiBaseUrl = trimTrailingSlash(requireText(apiBaseUrl, "Aura API base URL"));
        try {
            URI.create(this.apiBaseUrl);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("Aura API base URL is invalid", failure);
        }
        this.frameId = requireText(frameId, "Aura frame ID (AURA_FRAME_ID)");
        this.allowedFrameIds = allowedFrameIds == null
                ? Set.of()
                : allowedFrameIds.stream()
                        .filter(value -> value != null && !value.isBlank())
                        .map(String::trim)
                        .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (this.allowedFrameIds.isEmpty()) {
            throw new IllegalArgumentException(
                    "Aura frame allowlist is required: set AURA_FRAME_ALLOWLIST to include AURA_FRAME_ID");
        }
        if (!this.allowedFrameIds.contains(this.frameId)) {
            throw new IllegalArgumentException(
                    "Aura frame ID is not in the explicit frame allowlist (AURA_FRAME_ALLOWLIST); refusing to upload");
        }
        this.loginEnabled = loginEnabled;
        this.email = trimToNull(email);
        this.password = password == null || password.isBlank() ? null : password;
        if (loginEnabled) {
            if (this.email == null || this.password == null) {
                throw new IllegalArgumentException(
                        "Aura login is enabled but AURA_EMAIL and AURA_PASSWORD are not both configured");
            }
            this.userId = null;
            this.authToken = null;
        } else {
            if (userId == null || userId.isBlank() || authToken == null || authToken.isBlank()) {
                throw new IllegalArgumentException(
                        "Aura credentials are not configured: set AURA_USER_ID and AURA_AUTH_TOKEN");
            }
            this.userId = userId.trim();
            this.authToken = authToken;
        }
        this.tokenCacheFile = Objects.requireNonNull(tokenCacheFile, "tokenCacheFile");
        this.cognitoRegion = requireText(cognitoRegion, "Aura Cognito region");
        this.cognitoIdentityPoolId = requireText(cognitoIdentityPoolId, "Aura Cognito identity pool ID");
        this.s3Bucket = requireText(s3Bucket, "Aura S3 bucket");
        this.landscapePresentation =
                Objects.requireNonNull(landscapePresentation, "landscapePresentation");
        this.portraitPresentation =
                Objects.requireNonNull(portraitPresentation, "portraitPresentation");
    }

    public static AuraApiConfig from(SidecarConfig sidecarConfig) {
        Objects.requireNonNull(sidecarConfig, "sidecarConfig");
        SidecarConfig.Aura aura = Objects.requireNonNull(sidecarConfig.aura(), "sidecarConfig.aura");
        SidecarConfig.Aura.Login login = Objects.requireNonNull(aura.login(), "sidecarConfig.aura.login");
        SidecarConfig.Presentation presentation =
                Objects.requireNonNull(sidecarConfig.presentation(), "sidecarConfig.presentation");
        PresentationMode landscapePresentation = PresentationMode.parse(
                presentation.landscape(),
                "sidecar.presentation.landscape",
                "SIDECAR_PRESENTATION_LANDSCAPE");
        PresentationMode portraitPresentation = PresentationMode.parse(
                presentation.portrait(),
                "sidecar.presentation.portrait",
                "SIDECAR_PRESENTATION_PORTRAIT");
        String cacheOverride = optionalText(aura.tokenCacheFile());
        Path tokenCacheFile = cacheOverride == null
                ? Objects.requireNonNull(sidecarConfig.stateDir(), "stateDir")
                        .toAbsolutePath()
                        .normalize()
                        .resolve("aura-token.json")
                : Path.of(cacheOverride);
        return new AuraApiConfig(
                aura.apiBaseUrl(),
                optionalText(aura.frameId()),
                parseAllowlist(optionalText(aura.frameAllowlist())),
                optionalText(aura.userId()),
                optionalText(aura.authToken()),
                login.enabled(),
                optionalText(login.email()),
                optionalText(login.password()),
                tokenCacheFile,
                aura.cognitoRegion(),
                aura.cognitoIdentityPoolId(),
                aura.s3Bucket(),
                landscapePresentation,
                portraitPresentation);
    }

    public String apiBaseUrl() {
        return apiBaseUrl;
    }

    public String frameId() {
        return frameId;
    }

    public Set<String> allowedFrameIds() {
        return allowedFrameIds;
    }

    public String userId() {
        return userId;
    }

    public String authToken() {
        return authToken;
    }

    public boolean loginEnabled() {
        return loginEnabled;
    }

    public String email() {
        return email;
    }

    public String password() {
        return password;
    }

    public Path tokenCacheFile() {
        return tokenCacheFile;
    }

    public String cognitoRegion() {
        return cognitoRegion;
    }

    public String cognitoIdentityPoolId() {
        return cognitoIdentityPoolId;
    }

    public String s3Bucket() {
        return s3Bucket;
    }

    public PresentationMode landscapePresentation() {
        return landscapePresentation;
    }

    public PresentationMode portraitPresentation() {
        return portraitPresentation;
    }

    private static Set<String> parseAllowlist(String raw) {
        String text = optionalText(raw);
        if (text == null) {
            return Set.of();
        }
        Set<String> values = new LinkedHashSet<>();
        for (String part : text.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                values.add(trimmed);
            }
        }
        return Set.copyOf(values);
    }

    private static String optionalText(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String optionalText(Optional<String> value) {
        return value == null ? null : optionalText(value.orElse(null));
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value.trim();
    }

    private static String trimTrailingSlash(String value) {
        String text = value == null ? "" : value.trim();
        while (text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }
}
