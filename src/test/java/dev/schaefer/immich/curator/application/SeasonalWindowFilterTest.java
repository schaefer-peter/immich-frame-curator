package dev.schaefer.immich.curator.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class SeasonalWindowFilterTest {

    private static final LocalDate TARGET_DATE = LocalDate.of(2026, 12, 22);
    private static final Instant REFERENCE = Instant.parse("2026-12-22T12:00:00Z");
    private static final Instant SEASON_INSTANT = Instant.parse("2025-12-22T10:00:00Z");

    @Test
    void matchesDayOfYearWindowAcrossNewYearAndRejectsOtherSeasons() {
        SeasonalWindowFilter filter = new SeasonalWindowFilter(14, false, true, null, null);
        ImmichAsset jan3 = asset("jan-3", "IMAGE", Instant.parse("2025-01-03T10:00:00Z"), false, false, false);
        ImmichAsset dec10 = asset("dec-10", "IMAGE", Instant.parse("2024-12-10T10:00:00Z"), false, false, false);
        ImmichAsset june = asset("june", "IMAGE", Instant.parse("2025-06-15T10:00:00Z"), false, false, false);
        ImmichAsset jan5 = asset("jan-5", "IMAGE", Instant.parse("2025-01-05T10:00:00Z"), false, false, false);
        ImmichAsset jan6 = asset("jan-6", "IMAGE", Instant.parse("2025-01-06T10:00:00Z"), false, false, false);

        List<ImmichAsset> matched = filter.filter(List.of(jan3, dec10, june, jan5, jan6), TARGET_DATE);

        assertEquals(List.of("jan-3", "dec-10", "jan-5"), matched.stream().map(ImmichAsset::id).toList());

        List<ScoredAsset> scored = filter.score(List.of(jan3, dec10, june), REFERENCE);
        Set<String> scoredIds = scored.stream().map(scoredAsset -> scoredAsset.asset().id()).collect(Collectors.toSet());
        assertEquals(Set.of("jan-3", "dec-10"), scoredIds);
    }

    @Test
    void seasonUsesLocalCaptureDateAtNewYear() {
        LocalDateTime localCapture = LocalDateTime.of(2024, 12, 31, 23, 30);
        ImmichAsset localNewYearEve = new ImmichAsset(
                "local-nye",
                "IMAGE",
                "nye.jpg",
                Instant.parse("2025-01-01T00:30:00Z"),
                false,
                false,
                false,
                4000,
                3000,
                localCapture);
        SeasonalWindowFilter filter = new SeasonalWindowFilter(0, false, true, null, null);

        assertTrue(filter.matches(localNewYearEve, LocalDate.of(2024, 12, 31)));
        assertFalse(filter.matches(localNewYearEve, LocalDate.of(2025, 1, 1)));

        ImmichAsset fallback = new ImmichAsset(
                "fallback",
                "IMAGE",
                "fallback.jpg",
                Instant.parse("2025-01-01T07:30:00Z"),
                false,
                false,
                false,
                4000,
                3000);
        SeasonalWindowFilter losAngelesFilter = new SeasonalWindowFilter(
                0, false, true, null, null, ZoneId.of("America/Los_Angeles"));
        assertTrue(losAngelesFilter.matches(fallback, LocalDate.of(2024, 12, 31)));
    }

    @Test
    void rejectsImplausibleCaptureYears() {
        LocalDate target = LocalDate.of(2026, 12, 22);
        SeasonalWindowFilter filter = new SeasonalWindowFilter(14, false, true, null, null);
        ImmichAsset future = new ImmichAsset(
                "future",
                "IMAGE",
                "future.jpg",
                Instant.parse("2024-12-31T10:00:00Z"),
                false,
                false,
                false,
                4000,
                3000,
                LocalDateTime.of(4501, 1, 1, 0, 0));
        ImmichAsset ancient = new ImmichAsset(
                "ancient",
                "IMAGE",
                "ancient.jpg",
                Instant.parse("2024-12-31T10:00:00Z"),
                false,
                false,
                false,
                4000,
                3000,
                LocalDateTime.of(1899, 12, 31, 23, 0));
        ImmichAsset valid = new ImmichAsset(
                "valid",
                "IMAGE",
                "valid.jpg",
                Instant.parse("2024-12-31T10:00:00Z"),
                false,
                false,
                false,
                4000,
                3000,
                LocalDateTime.of(2024, 12, 31, 10, 0));

        assertFalse(filter.matches(future, target));
        assertFalse(filter.matches(ancient, target));
        assertTrue(filter.matches(valid, target));
    }

    @Test
    void excludesArchivedTrashedAndVideosWhenConfigured() {
        SeasonalWindowFilter filter = new SeasonalWindowFilter(14, false, true, null, null);
        ImmichAsset valid = asset("valid", "IMAGE", SEASON_INSTANT, false, false, false);
        ImmichAsset trashed = asset("trashed", "IMAGE", SEASON_INSTANT, false, false, true);
        ImmichAsset archived = asset("archived", "IMAGE", SEASON_INSTANT, false, true, false);
        ImmichAsset video = asset("video", "VIDEO", SEASON_INSTANT, false, false, false);

        List<ImmichAsset> filtered = filter.filter(List.of(valid, trashed, archived, video), TARGET_DATE);

        assertEquals(List.of("valid"), filtered.stream().map(ImmichAsset::id).toList());

        SeasonalWindowFilter allowVideos = new SeasonalWindowFilter(14, false, false, null, null);
        assertTrue(allowVideos.matches(video, TARGET_DATE));

        SeasonalWindowFilter favoritesOnly = new SeasonalWindowFilter(14, true, true, null, null);
        ImmichAsset favorite = asset("favorite", "IMAGE", SEASON_INSTANT, true, false, false);
        assertFalse(favoritesOnly.matches(valid, TARGET_DATE));
        assertTrue(favoritesOnly.matches(favorite, TARGET_DATE));
    }

    private static ImmichAsset asset(
            String id,
            String type,
            Instant takenAt,
            boolean favorite,
            boolean archived,
            boolean trashed) {
        return new ImmichAsset(id, type, id + ".jpg", takenAt, favorite, archived, trashed, 4000, 3000);
    }
}
