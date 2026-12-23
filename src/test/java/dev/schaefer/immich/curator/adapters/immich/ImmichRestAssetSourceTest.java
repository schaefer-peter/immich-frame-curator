package dev.schaefer.immich.curator.adapters.immich;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.application.SeasonalWindowFilter;
import dev.schaefer.immich.curator.config.ImmichConfig;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ImmichRestAssetSourceTest {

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

    private static ImmichRestAssetSource source(List<ImmichDtos.Asset> items, ZoneId zone) {
        ImmichApiClient client = (apiKey, request) -> new ImmichDtos.SearchResponse(
                new ImmichDtos.SearchAssets(items, null, items.size()));
        ImmichConfig config = new ImmichConfig() {
            @Override
            public String baseUrl() {
                return "http://localhost:2283";
            }

            @Override
            public Optional<String> apiKey() {
                return Optional.of("test-key");
            }
        };
        return new ImmichRestAssetSource(client, config, zone);
    }
}
