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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.jboss.logging.Logger;

@ApplicationScoped
public class SeasonalWindowFilter implements TimeWindowScorer {

    private static final Logger LOG = Logger.getLogger(SeasonalWindowFilter.class);

    private static final int DAYS_IN_YEAR = 365;
    private static final MonthDay LEAP_DAY = MonthDay.of(2, 29);
    private static final double FAVORITE_BOOST = 0.05;
    private static final List<String> SCREENSHOT_MARKERS =
            List.of("screenshot", "screen_shot", "screen shot", "bildschirmfoto");
    private static final List<String> DEFAULT_EXCLUDED_EXTENSIONS = List.of(
            "nef", "cr2", "cr3", "arw", "dng", "rw2", "orf", "raf", "pef", "srw",
            "3fr", "ari", "cap", "cin", "crw", "dcr", "erf", "fff", "iiq", "k25",
            "kdc", "mrw", "nrw", "ori", "raw", "rwl", "sr2", "srf", "x3f",
            "heic", "heif", "hif", "webp", "avif", "jxl", "jp2", "psd", "svg");

    private final int windowDays;
    private final boolean includeFavoritesOnly;
    private final boolean excludeVideos;
    private final Integer minWidth;
    private final Integer minHeight;
    private final ZoneId zone;
    private final boolean excludeScreenshots;
    private final Set<String> excludedExtensions;

    @Inject
    public SeasonalWindowFilter(CuratorConfig config) {
        this(
                config.windowDays(),
                config.includeFavoritesOnly(),
                config.excludeVideos(),
                config.minWidth().orElse(null),
                config.minHeight().orElse(null),
                ZoneId.of(config.timezone()),
                config.excludeScreenshots(),
                config.excludedExtensions());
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
        this(
                windowDays,
                includeFavoritesOnly,
                excludeVideos,
                minWidth,
                minHeight,
                zone,
                true,
                DEFAULT_EXCLUDED_EXTENSIONS);
    }

    public SeasonalWindowFilter(
            int windowDays,
            boolean includeFavoritesOnly,
            boolean excludeVideos,
            Integer minWidth,
            Integer minHeight,
            boolean excludeScreenshots,
            List<String> excludedExtensions) {
        this(
                windowDays,
                includeFavoritesOnly,
                excludeVideos,
                minWidth,
                minHeight,
                ZoneOffset.UTC,
                excludeScreenshots,
                excludedExtensions);
    }

    public SeasonalWindowFilter(
            int windowDays,
            boolean includeFavoritesOnly,
            boolean excludeVideos,
            Integer minWidth,
            Integer minHeight,
            ZoneId zone,
            boolean excludeScreenshots,
            List<String> excludedExtensions) {
        if (windowDays < 0) {
            throw new IllegalArgumentException("windowDays must not be negative");
        }
        this.windowDays = windowDays;
        this.includeFavoritesOnly = includeFavoritesOnly;
        this.excludeVideos = excludeVideos;
        this.minWidth = minWidth;
        this.minHeight = minHeight;
        this.zone = Objects.requireNonNull(zone, "zone");
        this.excludeScreenshots = excludeScreenshots;
        this.excludedExtensions = normalizeExtensions(excludedExtensions);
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
        if (excludeScreenshots && isScreenshot(asset.fileName())) {
            return false;
        }
        if (isExcludedExtension(asset.fileName())) {
            return false;
        }
        if (!meetsMinimumResolution(asset)) {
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
        int screenshotsSkipped = 0;
        int excludedExtensionsSkipped = 0;
        int lowResolutionSkipped = 0;
        List<ScoredAsset> scored = new ArrayList<>();
        for (ImmichAsset asset : candidates) {
            if (excludeScreenshots && isScreenshot(asset.fileName())) {
                screenshotsSkipped++;
                continue;
            }
            if (isExcludedExtension(asset.fileName())) {
                excludedExtensionsSkipped++;
                continue;
            }
            if (!meetsMinimumResolution(asset)) {
                lowResolutionSkipped++;
                continue;
            }
            if (matches(asset, targetDate)) {
                scored.add(new ScoredAsset(asset, score(asset, targetDate)));
            }
        }
        if (screenshotsSkipped > 0 || excludedExtensionsSkipped > 0) {
            LOG.infof(
                    "Skipped %d screenshot asset(s) and %d excluded-extension asset(s)",
                    screenshotsSkipped,
                    excludedExtensionsSkipped);
        }
        if (lowResolutionSkipped > 0) {
            LOG.infof(
                    "Skipped %d low-resolution or unknown-dimension asset(s)", lowResolutionSkipped);
        }
        return scored.stream()
                .sorted(Comparator.comparingDouble(ScoredAsset::score)
                        .reversed()
                        .thenComparing(scoredAsset -> scoredAsset.asset().id()))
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

    private boolean meetsMinimumResolution(ImmichAsset asset) {
        Integer width = asset.width();
        Integer height = asset.height();
        if (width == null || height == null || width <= 0 || height <= 0) {
            return false;
        }
        if (minWidth == null || minHeight == null) {
            return true;
        }
        int shorterSide = Math.min(width, height);
        int longerSide = Math.max(width, height);
        return shorterSide >= Math.min(minWidth, minHeight)
                && longerSide >= Math.max(minWidth, minHeight);
    }

    private static boolean isScreenshot(String fileName) {
        if (fileName == null) {
            return false;
        }
        String lower = fileName.toLowerCase(Locale.ROOT);
        for (String marker : SCREENSHOT_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private boolean isExcludedExtension(String fileName) {
        if (excludedExtensions.isEmpty() || fileName == null) {
            return false;
        }
        String trimmed = fileName.trim();
        int dot = trimmed.lastIndexOf('.');
        if (dot < 0 || dot == trimmed.length() - 1) {
            return false;
        }
        String extension = trimmed.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
        return excludedExtensions.contains(extension);
    }

    private static Set<String> normalizeExtensions(List<String> extensions) {
        if (extensions == null || extensions.isEmpty()) {
            return Set.of();
        }
        Set<String> normalized = new HashSet<>();
        for (String extension : extensions) {
            if (extension == null) {
                continue;
            }
            String value = extension.trim().toLowerCase(Locale.ROOT);
            while (value.startsWith(".")) {
                value = value.substring(1);
            }
            if (!value.isEmpty()) {
                normalized.add(value);
            }
        }
        return Set.copyOf(normalized);
    }

    private static int seasonDayIndex(LocalDate date) {
        MonthDay monthDay = MonthDay.from(date);
        if (LEAP_DAY.equals(monthDay)) {
            return LocalDate.of(2001, 2, 28).getDayOfYear() - 1;
        }
        return LocalDate.of(2001, monthDay.getMonthValue(), monthDay.getDayOfMonth()).getDayOfYear() - 1;
    }
}
