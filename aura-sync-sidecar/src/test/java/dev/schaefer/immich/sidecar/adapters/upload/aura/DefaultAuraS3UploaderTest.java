package dev.schaefer.immich.sidecar.adapters.upload.aura;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;

class DefaultAuraS3UploaderTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC);
    private static final AuraS3UploadRequest REQUEST = new AuraS3UploadRequest(
            "images.senseapp.co",
            "us-east-1",
            "us-east-1:b92826c0-8274-43db-abff-136977c13598",
            "asset-key.jpg",
            "hello".getBytes(StandardCharsets.UTF_8),
            "image/jpeg");
    private static final String EXPECTED_AUTHORIZATION =
            "AWS4-HMAC-SHA256 Credential=AKIAEXAMPLE/20261222/us-east-1/s3/aws4_request, "
                    + "SignedHeaders=content-type;host;x-amz-content-sha256;x-amz-date;"
                    + "x-amz-security-token, "
                    + "Signature=ea625649fee987cae56bab3719e981646d97e0f4d16c5f94063cfee00a839a80";

    @Test
    void uploadsWithPathStyleS3RequestAndExpectedSigV4Signature() {
        StubHttpClient httpClient = new StubHttpClient(request -> {
            if (request.uri().getHost().startsWith("cognito-identity.")) {
                String target = request.headers().firstValue("x-amz-target").orElse("");
                if (target.endsWith("GetId")) {
                    return response(request, 200, "{\"IdentityId\":\"identity-1\"}");
                }
                if (target.endsWith("GetCredentialsForIdentity")) {
                    return response(
                            request,
                            200,
                            "{\"Credentials\":{\"AccessKeyId\":\"AKIAEXAMPLE\","
                                    + "\"SecretKey\":\"secret-key\","
                                    + "\"SessionToken\":\"session-token\"}}");
                }
                throw new AssertionError("Unexpected Cognito target: " + target);
            }
            return response(request, 200, "");
        });
        DefaultAuraS3Uploader uploader = new DefaultAuraS3Uploader(httpClient, FIXED_CLOCK);

        AuraS3UploadResult result = uploader.upload(REQUEST);

        assertEquals("asset-key.jpg", result.key());
        assertEquals("\"etag-1\"", result.etag());
        assertEquals(3, httpClient.requests.size());
        HttpRequest s3Request = httpClient.requests.get(2);
        assertEquals("PUT", s3Request.method());
        assertEquals(
                "https://s3.us-east-1.amazonaws.com/images.senseapp.co/asset-key.jpg",
                s3Request.uri().toString());
        assertEquals("s3.us-east-1.amazonaws.com", s3Request.uri().getHost());
        assertEquals("/images.senseapp.co/asset-key.jpg", s3Request.uri().getRawPath());
        assertEquals("image/jpeg", s3Request.headers().firstValue("content-type").orElseThrow());
        assertEquals(
                "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                s3Request.headers().firstValue("x-amz-content-sha256").orElseThrow());
        assertEquals("20261222T120000Z", s3Request.headers().firstValue("x-amz-date").orElseThrow());
        assertEquals(
                "session-token", s3Request.headers().firstValue("x-amz-security-token").orElseThrow());
        assertEquals(
                EXPECTED_AUTHORIZATION,
                s3Request.headers().firstValue("authorization").orElseThrow());
    }

    @Test
    void transportFailureIncludesRedactedCauseClassAndDetail() {
        StubHttpClient httpClient = new StubHttpClient(request -> {
            if (request.uri().getHost().startsWith("cognito-identity.")) {
                String target = request.headers().firstValue("x-amz-target").orElse("");
                if (target.endsWith("GetId")) {
                    return response(request, 200, "{\"IdentityId\":\"identity-1\"}");
                }
                return response(
                        request,
                        200,
                        "{\"Credentials\":{\"AccessKeyId\":\"AKIAEXAMPLE\","
                                + "\"SecretKey\":\"secret-key\","
                                + "\"SessionToken\":\"session-token\"}}");
            }
            throw new SSLHandshakeException(
                    "PKIX path failed for secret-key sent with session-token");
        });
        DefaultAuraS3Uploader uploader = new DefaultAuraS3Uploader(httpClient, FIXED_CLOCK);

        AuraApiException failure =
                assertThrows(AuraApiException.class, () -> uploader.upload(REQUEST));

        assertTrue(failure.retryable());
        assertTrue(failure.getMessage().contains("S3 PutObject transport failed"), failure.getMessage());
        assertTrue(failure.getMessage().contains("javax.net.ssl.SSLHandshakeException"), failure.getMessage());
        assertTrue(failure.getMessage().contains("PKIX path failed"), failure.getMessage());
        assertTrue(failure.getMessage().contains("***REDACTED***"), failure.getMessage());
        assertFalse(failure.getMessage().contains("secret-key"), failure.getMessage());
        assertFalse(failure.getMessage().contains("session-token"), failure.getMessage());
    }

    @Test
    void s3ErrorStatusIsClassifiedAndKeepsHttpStatus() {
        StubHttpClient httpClient = new StubHttpClient(request -> {
            if (request.uri().getHost().startsWith("cognito-identity.")) {
                String target = request.headers().firstValue("x-amz-target").orElse("");
                if (target.endsWith("GetId")) {
                    return response(request, 200, "{\"IdentityId\":\"identity-1\"}");
                }
                return response(
                        request,
                        200,
                        "{\"Credentials\":{\"AccessKeyId\":\"AKIAEXAMPLE\","
                                + "\"SecretKey\":\"secret-key\","
                                + "\"SessionToken\":\"session-token\"}}");
            }
            return response(request, 503, "");
        });
        DefaultAuraS3Uploader uploader = new DefaultAuraS3Uploader(httpClient, FIXED_CLOCK);

        AuraApiException failure =
                assertThrows(AuraApiException.class, () -> uploader.upload(REQUEST));

        assertTrue(failure.retryable());
        assertTrue(failure.getMessage().contains("HTTP 503"), failure.getMessage());
    }

    private static HttpResponse<String> response(HttpRequest request, int status, String body) {
        return new StubResponse<>(
                request,
                status,
                body,
                HttpHeaders.of(Map.of("etag", List.of("\"etag-1\"")), (name, value) -> true));
    }

    private interface RequestHandler {
        HttpResponse<String> handle(HttpRequest request) throws IOException;
    }

    private static final class StubHttpClient extends HttpClient {

        private final RequestHandler handler;
        private final List<HttpRequest> requests = new ArrayList<>();

        private StubHttpClient(RequestHandler handler) {
            this.handler = handler;
        }

        @SuppressWarnings("unchecked")
        @Override
        public <T> HttpResponse<T> send(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler)
                throws IOException {
            requests.add(request);
            return (HttpResponse<T>) handler.handle(request);
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request,
                HttpResponse.BodyHandler<T> responseBodyHandler,
                HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            return null;
        }

        @Override
        public SSLParameters sslParameters() {
            return null;
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }
    }

    private static final class StubResponse<T> implements HttpResponse<T> {

        private final HttpRequest request;
        private final int statusCode;
        private final T body;
        private final HttpHeaders headers;

        private StubResponse(HttpRequest request, int statusCode, T body, HttpHeaders headers) {
            this.request = request;
            this.statusCode = statusCode;
            this.body = body;
            this.headers = headers;
        }

        @Override
        public int statusCode() {
            return statusCode;
        }

        @Override
        public HttpRequest request() {
            return request;
        }

        @Override
        public Optional<HttpResponse<T>> previousResponse() {
            return Optional.empty();
        }

        @Override
        public HttpHeaders headers() {
            return headers;
        }

        @Override
        public T body() {
            return body;
        }

        @Override
        public Optional<SSLSession> sslSession() {
            return Optional.empty();
        }

        @Override
        public URI uri() {
            return request.uri();
        }

        @Override
        public HttpClient.Version version() {
            return HttpClient.Version.HTTP_1_1;
        }
    }
}
