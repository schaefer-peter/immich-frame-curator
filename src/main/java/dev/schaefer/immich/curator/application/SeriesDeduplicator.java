package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@ApplicationScoped
public class SeriesDeduplicator implements Deduplicator {

    private static final Comparator<ScoredAsset> BEST_FIRST = Comparator
            .comparing((ScoredAsset scored) -> scored.asset().favorite())
            .reversed()
            .thenComparing(Comparator.comparingLong((ScoredAsset scored) -> resolution(scored.asset())).reversed())
            .thenComparing(Comparator.comparingDouble(ScoredAsset::score).reversed())
            .thenComparing((ScoredAsset scored) -> scored.asset().takenAt())
            .thenComparing((ScoredAsset scored) -> scored.asset().id());

    private final Duration dedupWindow;
    private final int maxPerSeries;

    @Inject
    public SeriesDeduplicator(CuratorConfig config) {
        this(config.dedupWindowMinutes(), config.maxPerSeries());
    }

    public SeriesDeduplicator(int dedupWindowMinutes, int maxPerSeries) {
        if (dedupWindowMinutes < 0) {
            throw new IllegalArgumentException("dedupWindowMinutes must not be negative");
        }
        if (maxPerSeries < 1) {
            throw new IllegalArgumentException("maxPerSeries must be at least 1");
        }
        this.dedupWindow = Duration.ofMinutes(dedupWindowMinutes);
        this.maxPerSeries = maxPerSeries;
    }

    @Override
    public List<ScoredAsset> deduplicate(List<ScoredAsset> candidates) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        List<ScoredAsset> sorted = candidates.stream()
                .sorted(Comparator.comparing((ScoredAsset scored) -> scored.asset().takenAt())
                        .thenComparing(scored -> scored.asset().id()))
                .toList();

        List<ScoredAsset> result = new ArrayList<>();
        List<ScoredAsset> series = new ArrayList<>();
        Instant seriesStart = null;

        for (ScoredAsset candidate : sorted) {
            Instant takenAt = candidate.asset().takenAt();
            if (seriesStart == null || Duration.between(seriesStart, takenAt).compareTo(dedupWindow) <= 0) {
                if (seriesStart == null) {
                    seriesStart = takenAt;
                }
                series.add(candidate);
            } else {
                result.addAll(bestOf(series));
                series = new ArrayList<>();
                series.add(candidate);
                seriesStart = takenAt;
            }
        }
        if (!series.isEmpty()) {
            result.addAll(bestOf(series));
        }
        return List.copyOf(result);
    }

    private List<ScoredAsset> bestOf(List<ScoredAsset> series) {
        return series.stream().sorted(BEST_FIRST).limit(maxPerSeries).toList();
    }

    private static long resolution(ImmichAsset asset) {
        long width = asset.width() == null ? 0 : asset.width();
        long height = asset.height() == null ? 0 : asset.height();
        return width * height;
    }
}
