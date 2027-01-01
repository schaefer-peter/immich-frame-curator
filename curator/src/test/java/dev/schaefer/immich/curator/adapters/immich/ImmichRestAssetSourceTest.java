package dev.schaefer.immich.curator.adapters.immich;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.application.SeasonalWindowFilter;
import dev.schaefer.immich.curator.config.ImmichConfig;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ImmichRestAssetSourceTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC);
    private static final byte[] IMAGE_BYTES = "image-bytes".getBytes(StandardCharsets.UTF_8);

    @Test
    void prefersLocalDateTimeAndFallsBackToFileCreatedAtInConfiguredTimezone() {
        ImmichDtos.Asset withLocalDateTime = new ImmichDtos.Asset(
                "local",
                "IMAGE",
                "local.jpg",
                "2025-01-01T00:30:00Z",
                "2024-12-31T23:30:00.000Z",
                false,
                false,
                false,
                4000,
                3000);
        ImmichAsset local = source(List.of(withLocalDateTime), ZoneOffset.UTC).fetchAssets().get(0);

        assertEquals(LocalDateTime.of(2024, 12, 31, 23, 30), local.localDateTime());
        SeasonalWindowFilter filter = new SeasonalWindowFilter(0, false, true, null, null);
        assertTrue(filter.matches(local, LocalDate.of(2024, 12, 31)));
        assertFalse(filter.matches(local, LocalDate.of(2025, 1, 1)));

        ImmichDtos.Asset withoutLocalDateTime = new ImmichDtos.Asset(
                "fallback",
                "IMAGE",
                "fallback.jpg",
                "2025-01-01T07:30:00Z",
                null,
                false,
                false,
                false,
                4000,
                3000);
        ZoneId losAngeles = ZoneId.of("America/Los_Angeles");
        ImmichAsset fallback = source(List.of(withoutLocalDateTime), losAngeles).fetchAssets().get(0);

        assertNull(fallback.localDateTime());
        assertEquals(Instant.parse("2025-01-01T07:30:00Z"), fallback.takenAt());
        SeasonalWindowFilter losAngelesFilter =
                new SeasonalWindowFilter(0, false, true, null, null, losAngeles);
        assertTrue(losAngelesFilter.matches(fallback, LocalDate.of(2024, 12, 31)));
    }

    @Test
    void aggregatesMultiplePagesUntilNextPageIsNullOrEmpty() {
        Map<Integer, ImmichDtos.SearchResponse> responses = Map.of(
                1, response(
                        List.of(
                                asset("asset-a", "2024-12-31T10:00:00", null),
                                asset("asset-b", "2024-12-31T11:00:00", null)),
                        "2"),
                2, response(
                        List.of(asset("asset-c", "2024-12-31T12:00:00", null)),
                        "3"),
                3, response(
                        List.of(asset("asset-d", "2024-12-31T13:00:00", null)),
                        ""));
        List<Integer> requestedPages = new ArrayList<>();
        ImmichApiClient client = (apiKey, request) -> {
            requestedPages.add(request.page());
            return responses.get(request.page());
        };
        ImmichRestAssetSource source =
                new ImmichRestAssetSource(client, config(), ZoneOffset.UTC, 10, CLOCK);

        List<ImmichAsset> assets = source.fetchAssets();

        assertEquals(List.of(1, 2, 3), requestedPages);
        assertEquals(
                List.of("asset-a", "asset-b", "asset-c", "asset-d"),
                assets.stream().map(ImmichAsset::id).toList());
    }

    @Test
    void stopsAtMaxPagesSafetyLimit() {
        List<Integer> requestedPages = new ArrayList<>();
        ImmichApiClient client = (apiKey, request) -> {
            requestedPages.add(request.page());
            return response(
                    List.of(asset("asset-" + request.page(), "2024-12-31T10:00:00", null)),
                    String.valueOf(request.page() + 1));
        };
        ImmichRestAssetSource source =
                new ImmichRestAssetSource(client, config(), ZoneOffset.UTC, 2, CLOCK);

        ImmichRestAssetSource.FetchResult result = source.fetchWithStats();

        assertEquals(List.of(1, 2), requestedPages);
        assertEquals(2, result.pagesFetched());
        assertTrue(result.safetyCapReached());
        assertEquals(
                List.of("asset-1", "asset-2"),
                result.assets().stream().map(ImmichAsset::id).toList());
    }

    @Test
    void excludesAndCountsImplausibleCaptureDates() {
        ImmichDtos.SearchResponse response = response(
                List.of(
                        asset("valid", "2024-12-31T10:00:00", null),
                        asset("future-4501", "4501-01-01T00:00:00", null),
                        new ImmichDtos.Asset(
                                "future-file-created",
                                "IMAGE",
                                "future.jpg",
                                "4501-01-01T00:00:00Z",
                                null,
                                false,
                                false,
                                false,
                                4000,
                                3000),
                        asset("ancient", "1899-12-31T23:00:00", null)),
                null);
        ImmichApiClient client = (apiKey, request) -> response;
        ImmichRestAssetSource source =
                new ImmichRestAssetSource(client, config(), ZoneOffset.UTC, 10, CLOCK);

        ImmichRestAssetSource.FetchResult result = source.fetchWithStats();

        assertEquals(List.of("valid"), result.assets().stream().map(ImmichAsset::id).toList());
        assertEquals(1, result.pagesFetched());
        assertFalse(result.safetyCapReached());
        assertEquals(3, result.skippedImplausibleDates());
    }

    @Test
    void downloadOriginalRetriesTransientFailuresThenSucceeds() {
        AtomicInteger attempts = new AtomicInteger();
        ImmichDownloadClient downloadClient = (apiKey, assetId) -> {
            assertEquals("test-key", apiKey);
            assertEquals("asset-a", assetId);
            int attempt = attempts.incrementAndGet();
            if (attempt < 3) {
                return Response.status(503).build();
            }
            return Response.ok(IMAGE_BYTES).build();
        };
        ImmichRestAssetSource source = sourceWithDownload(downloadClient, 3);

        Optional<byte[]> bytes = source.downloadOriginal("asset-a");

        assertTrue(bytes.isPresent());
        assertArrayEquals(IMAGE_BYTES, bytes.get());
        assertEquals(3, attempts.get());
    }

    @Test
    void downloadOriginalRetriesNetworkErrorsAndRateLimits() {
        AtomicInteger attempts = new AtomicInteger();
        ImmichDownloadClient downloadClient = (apiKey, assetId) -> {
            int attempt = attempts.incrementAndGet();
            if (attempt == 1) {
                throw new ProcessingException("connection reset");
            }
            if (attempt == 2) {
                return Response.status(429).build();
            }
            return Response.ok(IMAGE_BYTES).build();
        };
        ImmichRestAssetSource source = sourceWithDownload(downloadClient, 3);

        Optional<byte[]> bytes = source.downloadOriginal("asset-a");

        assertTrue(bytes.isPresent());
        assertArrayEquals(IMAGE_BYTES, bytes.get());
        assertEquals(3, attempts.get());
    }

    @Test
    void downloadOriginalSkipsPermanentlyFailedAssetWithoutRetrying() {
        AtomicInteger attempts = new AtomicInteger();
        ImmichDownloadClient downloadClient = (apiKey, assetId) -> {
            attempts.incrementAndGet();
            return Response.status(404).build();
        };
        ImmichRestAssetSource source = sourceWithDownload(downloadClient, 3);

        Optional<byte[]> bytes = source.downloadOriginal("missing");

        assertTrue(bytes.isEmpty());
        assertEquals(1, attempts.get());
    }

    @Test
    void downloadOriginalSkipsAssetAfterExhaustingTransientRetries() {
        AtomicInteger attempts = new AtomicInteger();
        ImmichDownloadClient downloadClient = (apiKey, assetId) -> {
            attempts.incrementAndGet();
            return Response.status(500).build();
        };
        ImmichRestAssetSource source = sourceWithDownload(downloadClient, 3);

        Optional<byte[]> bytes = source.downloadOriginal("flaky");

        assertTrue(bytes.isEmpty());
        assertEquals(3, attempts.get());
    }

    private static ImmichRestAssetSource source(List<ImmichDtos.Asset> items, ZoneId zone) {
        ImmichApiClient client = (apiKey, request) -> response(items, null);
        return new ImmichRestAssetSource(client, config(), zone, 100, CLOCK);
    }

    private static ImmichRestAssetSource sourceWithDownload(
            ImmichDownloadClient downloadClient, int maxAttempts) {
        ImmichApiClient searchClient = (apiKey, request) -> response(List.of(), null);
        return new ImmichRestAssetSource(
                searchClient,
                downloadClient,
                config(),
                ZoneOffset.UTC,
                10,
                CLOCK,
                maxAttempts,
                0);
    }

    private static ImmichDtos.SearchResponse response(
            List<ImmichDtos.Asset> items, String nextPage) {
        return new ImmichDtos.SearchResponse(
                new ImmichDtos.SearchAssets(items, nextPage, items.size()));
    }

    private static ImmichDtos.Asset asset(String id, String localDateTime, String fileCreatedAt) {
        return new ImmichDtos.Asset(
                id,
                "IMAGE",
                id + ".jpg",
                fileCreatedAt != null ? fileCreatedAt : "2025-01-01T00:00:00Z",
                localDateTime,
                false,
                false,
                false,
                4000,
                3000);
    }

    private static ImmichConfig config() {
        return new ImmichConfig() {
            @Override
            public String baseUrl() {
                return "http://localhost:2283";
            }

            @Override
            public Optional<String> apiKey() {
                return Optional.of("test-key");
            }
        };
    }
}
