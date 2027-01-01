package dev.schaefer.immich.curator.application;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class SeriesDeduplicatorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void groupsBurstWithinWindowAndKeepsFavorite() {
        Instant start = CLOCK.instant();
        ScoredAsset first = scored("burst-1", start, false, 6000, 4000, 0.95);
        ScoredAsset favorite = scored("burst-2", start.plusSeconds(2 * 60), true, 3000, 2000, 0.90);
        ScoredAsset third = scored("burst-3", start.plusSeconds(5 * 60), false, 8000, 6000, 0.99);
        ScoredAsset later = scored("later", start.plusSeconds(20 * 60), false, 1000, 1000, 0.80);
        SeriesDeduplicator deduplicator = new SeriesDeduplicator(10, 1);

        List<ScoredAsset> result = deduplicator.deduplicate(List.of(later, first, third, favorite));

        assertEquals(List.of("burst-2", "later"), ids(result));
    }

    @Test
    void prefersHigherResolutionWhenNoFavoriteExists() {
        Instant start = CLOCK.instant();
        ScoredAsset small = scored("small", start, false, 2000, 1000, 0.99);
        ScoredAsset large = scored("large", start.plusSeconds(60), false, 4000, 3000, 0.80);
        ScoredAsset medium = scored("medium", start.plusSeconds(120), false, 3000, 2000, 0.90);
        SeriesDeduplicator deduplicator = new SeriesDeduplicator(10, 1);

        List<ScoredAsset> result = deduplicator.deduplicate(List.of(small, medium, large));

        assertEquals(List.of("large"), ids(result));
    }

    @Test
    void equalTimestampsAreDeterministicRegardlessOfInputOrder() {
        Instant timestamp = Instant.parse("2026-12-22T12:00:00Z");
        ScoredAsset assetA = scored("asset-a", timestamp, false, 4000, 3000, 0.9);
        ScoredAsset assetB = scored("asset-b", timestamp, false, 4000, 3000, 0.9);
        SeriesDeduplicator deduplicator = new SeriesDeduplicator(10, 1);

        assertEquals(
                List.of("asset-a"),
                ids(deduplicator.deduplicate(List.of(assetB, assetA))));
        assertEquals(
                ids(deduplicator.deduplicate(List.of(assetB, assetA))),
                ids(deduplicator.deduplicate(List.of(assetA, assetB))));
    }

    @Test
    void dateOnlyMidnightTimestampsAreNotCollapsed() {
        Instant takenAt = Instant.parse("2025-01-01T07:00:00Z");
        LocalDateTime midnight = LocalDateTime.of(2025, 1, 1, 0, 0);
        ScoredAsset scanA = scored("scan-a", takenAt, false, 3000, 2000, 0.9, midnight);
        ScoredAsset scanB = scored("scan-b", takenAt, false, 3000, 2000, 0.9, midnight);
        SeriesDeduplicator deduplicator = new SeriesDeduplicator(10, 1);

        List<ScoredAsset> result = deduplicator.deduplicate(List.of(scanB, scanA));

        assertEquals(List.of("scan-a", "scan-b"), ids(result));
    }

    private static List<String> ids(List<ScoredAsset> assets) {
        return assets.stream().map(scored -> scored.asset().id()).toList();
    }

    private static ScoredAsset scored(
            String id,
            Instant takenAt,
            boolean favorite,
            int width,
            int height,
            double score) {
        return scored(id, takenAt, favorite, width, height, score, null);
    }

    private static ScoredAsset scored(
            String id,
            Instant takenAt,
            boolean favorite,
            int width,
            int height,
            double score,
            LocalDateTime localDateTime) {
        ImmichAsset asset = new ImmichAsset(
                id, "IMAGE", id + ".jpg", takenAt, favorite, false, false, width, height, localDateTime);
        return new ScoredAsset(asset, score);
    }
}
