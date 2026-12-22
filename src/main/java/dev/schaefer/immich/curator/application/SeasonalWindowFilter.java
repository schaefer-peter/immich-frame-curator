package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;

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

    @Inject
    public SeasonalWindowFilter(CuratorConfig config) {
        this(
                config.windowDays(),
                config.includeFavoritesOnly(),
                config.excludeVideos(),
                config.minWidth().orElse(null),
                config.minHeight().orElse(null));
    }

    public SeasonalWindowFilter(
            int windowDays,
            boolean includeFavoritesOnly,
            boolean excludeVideos,
            Integer minWidth,
            Integer minHeight) {
        if (windowDays < 0) {
            throw new IllegalArgumentException("windowDays must not be negative");
        }
        this.windowDays = windowDays;
        this.includeFavoritesOnly = includeFavoritesOnly;
        this.excludeVideos = excludeVideos;
        this.minWidth = minWidth;
        this.minHeight = minHeight;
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
        LocalDate takenOn = LocalDate.ofInstant(asset.takenAt(), ZoneOffset.UTC);
        return seasonalDayDistance(takenOn, targetDate) <= windowDays;
    }

    @Override
    public List<ScoredAsset> score(List<ImmichAsset> candidates, Instant now) {
        LocalDate targetDate = LocalDate.ofInstant(now, ZoneOffset.UTC);
        return candidates.stream()
                .filter(asset -> matches(asset, targetDate))
                .map(asset -> new ScoredAsset(asset, score(asset, targetDate)))
                .sorted(Comparator.comparingDouble(ScoredAsset::score)
                        .reversed()
                        .thenComparing(scored -> scored.asset().id()))
                .toList();
    }

    public double score(ImmichAsset asset, LocalDate targetDate) {
        LocalDate takenOn = LocalDate.ofInstant(asset.takenAt(), ZoneOffset.UTC);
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
