package dev.schaefer.immich.sidecar.adapters.upload.aura;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import javax.crypto.Mac;
import dev.schaefer.immich.sidecar.config.SecretRedactor;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Default {@link AuraS3Uploader}: obtains temporary Cognito identity-pool credentials over HTTP and
 * uploads bytes to S3 with AWS SigV4. Credentials, signatures and response bodies are never logged
 * or included in error messages.
 */
public final class DefaultAuraS3Uploader implements AuraS3Uploader {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    private static final DateTimeFormatter AMZ_DATE_FORMAT = DateTimeFormatter
            .ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT)
            .withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter
            .ofPattern("yyyyMMdd", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private final HttpClient httpClient;
    private final Clock clock;

    public DefaultAuraS3Uploader() {
        this(HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build(), Clock.systemUTC());
    }

    DefaultAuraS3Uploader(HttpClient httpClient, Clock clock) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public AuraS3UploadResult upload(AuraS3UploadRequest request) {
        Objects.requireNonNull(request, "request");
        Credentials credentials = fetchCredentials(request);
        return putObject(request, credentials);
    }

    private Credentials fetchCredentials(AuraS3UploadRequest request) {
        String endpoint = "https://cognito-identity." + request.region() + ".amazonaws.com/";
        JsonNode identityResponse = postCognito(
                endpoint,
                "AWSCognitoIdentityService.GetId",
                Map.of("IdentityPoolId", request.identityPoolId()),
                "Cognito GetId");
        String identityId = AuraJson.textValue(identityResponse, "IdentityId");
        if (identityId == null) {
            throw new AuraApiException("Cognito GetId response did not include an identity ID");
        }
        JsonNode credentialsResponse = postCognito(
                endpoint,
                "AWSCognitoIdentityService.GetCredentialsForIdentity",
                Map.of("IdentityId", identityId),
                "Cognito GetCredentialsForIdentity");
        JsonNode credentials = credentialsResponse == null ? null : credentialsResponse.get("Credentials");
        if (credentials == null || !credentials.isObject()) {
            throw new AuraApiException("Cognito response did not include temporary credentials");
        }
        String accessKey = AuraJson.textValue(credentials, "AccessKeyId");
        String secretKey = AuraJson.textValue(credentials, "SecretKey");
        String sessionToken = AuraJson.textValue(credentials, "SessionToken");
        if (accessKey == null || secretKey == null || sessionToken == null) {
            throw new AuraApiException("Cognito temporary credentials are incomplete");
        }
        return new Credentials(accessKey, secretKey, sessionToken);
    }

    private JsonNode postCognito(
            String endpoint, String target, Map<String, Object> body, String operation) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(REQUEST_TIMEOUT)
                .header("content-type", "application/x-amz-json-1.1")
                .header("x-amz-target", target)
                .POST(HttpRequest.BodyPublishers.ofString(
                        OBJECT_MAPPER.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(
                    request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new AuraApiException(
                        operation + " failed with HTTP " + response.statusCode(),
                        AuraHttpStatuses.isRetryable(response.statusCode()));
            }
            String responseBody = response.body();
            if (responseBody == null || responseBody.isBlank()) {
                return OBJECT_MAPPER.createObjectNode();
            }
            return OBJECT_MAPPER.readTree(responseBody);
        } catch (IOException failure) {
            throw AuraApiException.retryable(transportFailureMessage(operation, failure, SecretRedactor.of()));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AuraApiException(operation + " was interrupted");
        } catch (RuntimeException failure) {
            if (failure instanceof AuraApiException apiFailure) {
                throw apiFailure;
            }
            throw new AuraApiException(operation + " returned invalid JSON");
        }
    }

    private AuraS3UploadResult putObject(AuraS3UploadRequest request, Credentials credentials) {
        byte[] payload = request.bytes();
        String amzDate = AMZ_DATE_FORMAT.format(clock.instant());
        String date = DATE_FORMAT.format(clock.instant());
        String host = "s3." + request.region() + ".amazonaws.com";
        String encodedBucket = percentEncode(request.bucket());
        String encodedKey = percentEncode(request.key());
        String canonicalUri = "/" + encodedBucket + "/" + encodedKey;
        String payloadHash = sha256Hex(payload);
        String scope = date + "/" + request.region() + "/s3/aws4_request";

        Map<String, String> canonicalHeaders = new TreeMap<>();
        canonicalHeaders.put("content-type", request.contentType());
        canonicalHeaders.put("host", host);
        canonicalHeaders.put("x-amz-content-sha256", payloadHash);
        canonicalHeaders.put("x-amz-date", amzDate);
        canonicalHeaders.put("x-amz-security-token", credentials.sessionToken());
        String signedHeaders = String.join(";", canonicalHeaders.keySet());
        StringBuilder canonicalRequest = new StringBuilder();
        canonicalRequest.append("PUT\n");
        canonicalRequest.append(canonicalUri).append("\n");
        canonicalRequest.append("\n");
        for (Map.Entry<String, String> header : canonicalHeaders.entrySet()) {
            canonicalRequest.append(header.getKey())
                    .append(":")
                    .append(header.getValue().strip())
                    .append("\n");
        }
        canonicalRequest.append("\n");
        canonicalRequest.append(signedHeaders).append("\n");
        canonicalRequest.append(payloadHash);
        String stringToSign = ALGORITHM + "\n"
                + amzDate + "\n"
                + scope + "\n"
                + sha256Hex(canonicalRequest.toString().getBytes(StandardCharsets.UTF_8));
        byte[] signingKey = signingKey(credentials.secretKey(), date, request.region());
        String signature = HexFormat.of()
                .formatHex(hmacSha256(signingKey, stringToSign.getBytes(StandardCharsets.UTF_8)));
        String authorization = ALGORITHM
                + " Credential=" + credentials.accessKey() + "/" + scope
                + ", SignedHeaders=" + signedHeaders
                + ", Signature=" + signature;

        URI uri = URI.create("https://" + host + canonicalUri);
        HttpRequest httpRequest = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("content-type", request.contentType())
                .header("x-amz-content-sha256", payloadHash)
                .header("x-amz-date", amzDate)
                .header("x-amz-security-token", credentials.sessionToken())
                .header("authorization", authorization)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(
                    httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new AuraApiException(
                        "S3 PutObject failed with HTTP " + response.statusCode(),
                        AuraHttpStatuses.isRetryable(response.statusCode()));
            }
            String etag = response.headers().firstValue("etag").orElse(null);
            return new AuraS3UploadResult(request.key(), etag);
        } catch (IOException failure) {
            SecretRedactor redactor = SecretRedactor.of(
                    credentials.accessKey(), credentials.secretKey(), credentials.sessionToken());
            throw AuraApiException.retryable(
                    transportFailureMessage("S3 PutObject", failure, redactor));
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AuraApiException("S3 PutObject was interrupted");
        }
    }

    private static String transportFailureMessage(
            String operation, IOException failure, SecretRedactor redactor) {
        String detail = failure.getMessage();
        redactor = redactor == null ? SecretRedactor.of() : redactor;
        String suffix = detail == null || detail.isBlank()
                ? failure.getClass().getName()
                : failure.getClass().getName() + ": " + redactor.redact(detail);
        return operation + " transport failed: " + suffix;
    }

    private static byte[] signingKey(String secretKey, String date, String region) {
        byte[] dateKey = hmacSha256(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        byte[] regionKey = hmacSha256(dateKey, region);
        byte[] serviceKey = hmacSha256(regionKey, "s3");
        return hmacSha256(serviceKey, "aws4_request");
    }

    private static byte[] hmacSha256(byte[] key, String data) {
        return hmacSha256(key, data.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data);
        } catch (NoSuchAlgorithmException | InvalidKeyException failure) {
            throw new IllegalStateException("HmacSHA256 is unavailable", failure);
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String percentEncode(String value) {
        StringBuilder encoded = new StringBuilder();
        for (byte raw : value.getBytes(StandardCharsets.UTF_8)) {
            int current = raw & 0xFF;
            char character = (char) current;
            if ((character >= 'A' && character <= 'Z')
                    || (character >= 'a' && character <= 'z')
                    || (character >= '0' && character <= '9')
                    || character == '-'
                    || character == '_'
                    || character == '.'
                    || character == '~') {
                encoded.append(character);
            } else {
                encoded.append('%');
                encoded.append(String.format(Locale.ROOT, "%02X", current));
            }
        }
        return encoded.toString();
    }

    private static final class Credentials {

        private final String accessKey;
        private final String secretKey;
        private final String sessionToken;

        private Credentials(String accessKey, String secretKey, String sessionToken) {
            this.accessKey = accessKey;
            this.secretKey = secretKey;
            this.sessionToken = sessionToken;
        }

        private String accessKey() {
            return accessKey;
        }

        private String secretKey() {
            return secretKey;
        }

        private String sessionToken() {
            return sessionToken;
        }
    }
}
