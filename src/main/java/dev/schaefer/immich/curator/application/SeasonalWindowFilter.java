package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.CaptureDates;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

@ApplicationScoped
public class SeasonalWindowFilter implements TimeWindowScorer {

    private static final int DAYS_IN_YEAR = 365;
    private static final MonthDay LEAP_DAY = MonthDay.of(2, 29);
    private static final double FAVORITE_BOOST = 0.05;

    private final int windowDays;
    private final boolean includeFavoritesOnly;
    private final boolean excludeVideos;
    private final Integer minWidth;
    private final Integer minHeight;
    private final ZoneId zone;

    @Inject
    public SeasonalWindowFilter(CuratorConfig config) {
        this(
                config.windowDays(),
                config.includeFavoritesOnly(),
                config.excludeVideos(),
                config.minWidth().orElse(null),
                config.minHeight().orElse(null),
                ZoneId.of(config.timezone()));
    }

    public SeasonalWindowFilter(
            int windowDays,
            boolean includeFavoritesOnly,
            boolean excludeVideos,
            Integer minWidth,
            Integer minHeight) {
        this(windowDays, includeFavoritesOnly, excludeVideos, minWidth, minHeight, ZoneOffset.UTC);
    }

    public SeasonalWindowFilter(
            int windowDays,
            boolean includeFavoritesOnly,
            boolean excludeVideos,
            Integer minWidth,
            Integer minHeight,
            ZoneId zone) {
        if (windowDays < 0) {
            throw new IllegalArgumentException("windowDays must not be negative");
        }
        this.windowDays = windowDays;
        this.includeFavoritesOnly = includeFavoritesOnly;
        this.excludeVideos = excludeVideos;
        this.minWidth = minWidth;
        this.minHeight = minHeight;
        this.zone = Objects.requireNonNull(zone, "zone");
    }

    public List<ImmichAsset> filter(List<ImmichAsset> assets, LocalDate targetDate) {
        return assets.stream().filter(asset -> matches(asset, targetDate)).toList();
    }

    public boolean matches(ImmichAsset asset, LocalDate targetDate) {
        if (asset.archived() || asset.trashed()) {
            return false;
        }
        if (excludeVideos && asset.isVideo()) {
            return false;
        }
        if (includeFavoritesOnly && !asset.favorite()) {
            return false;
        }
        if (minWidth != null && (asset.width() == null || asset.width() < minWidth)) {
            return false;
        }
        if (minHeight != null && (asset.height() == null || asset.height() < minHeight)) {
            return false;
        }
        LocalDate takenOn = CaptureDates.resolve(asset, zone);
        if (!CaptureDates.isPlausible(takenOn, targetDate.getYear())) {
            return false;
        }
        return seasonalDayDistance(takenOn, targetDate) <= windowDays;
    }

    @Override
    public List<ScoredAsset> score(List<ImmichAsset> candidates, Instant now) {
        LocalDate targetDate = LocalDate.ofInstant(now, zone);
        return candidates.stream()
                .filter(asset -> matches(asset, targetDate))
                .map(asset -> new ScoredAsset(asset, score(asset, targetDate)))
                .sorted(Comparator.comparingDouble(ScoredAsset::score)
                        .reversed()
                        .thenComparing(scored -> scored.asset().id()))
                .toList();
    }

    public double score(ImmichAsset asset, LocalDate targetDate) {
        LocalDate takenOn = CaptureDates.resolve(asset, zone);
        if (!CaptureDates.isPlausible(takenOn, targetDate.getYear())) {
            return 0.0;
        }
        int distance = seasonalDayDistance(takenOn, targetDate);
        double baseScore = 1.0 - (distance / (windowDays + 1.0));
        if (!includeFavoritesOnly && asset.favorite()) {
            return Math.min(1.0, baseScore + FAVORITE_BOOST);
        }
        return baseScore;
    }

    public static int seasonalDayDistance(LocalDate first, LocalDate second) {
        int firstIndex = seasonDayIndex(first);
        int secondIndex = seasonDayIndex(second);
        int difference = Math.abs(firstIndex - secondIndex);
        return Math.min(difference, DAYS_IN_YEAR - difference);
    }

    private static int seasonDayIndex(LocalDate date) {
        MonthDay monthDay = MonthDay.from(date);
        if (LEAP_DAY.equals(monthDay)) {
            return LocalDate.of(2001, 2, 28).getDayOfYear() - 1;
        }
        return LocalDate.of(2001, monthDay.getMonthValue(), monthDay.getDayOfMonth()).getDayOfYear() - 1;
    }
}
