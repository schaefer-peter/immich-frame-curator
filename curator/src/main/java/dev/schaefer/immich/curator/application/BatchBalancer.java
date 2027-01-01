package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.domain.CaptureDates;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class BatchBalancer {

    public static final int DEFAULT_MAX_PER_DAY = 3;
    public static final int DEFAULT_MAX_PER_YEAR = 10;

    private BatchBalancer() {
    }

    /**
     * Applies soft per-day and per-year caps in rank order, then backfills remaining slots from
     * the capped assets in rank order. A cap of zero or less disables that dimension.
     */
    public static List<ScoredAsset> balance(
            List<ScoredAsset> ranked, int batchSize, ZoneId zone, int maxPerDay, int maxPerYear) {
        Objects.requireNonNull(ranked, "ranked");
        Objects.requireNonNull(zone, "zone");
        if (batchSize <= 0 || ranked.isEmpty()) {
            return List.of();
        }
        Map<LocalDate, Integer> perDay = new HashMap<>();
        Map<Integer, Integer> perYear = new HashMap<>();
        Set<String> chosenIds = new HashSet<>();

        for (ScoredAsset scored : ranked) {
            if (chosenIds.size() >= batchSize) {
                break;
            }
            String assetId = scored.asset().id();
            if (chosenIds.contains(assetId)) {
                continue;
            }
            LocalDate captureDate = CaptureDates.resolve(scored.asset(), zone);
            boolean dayAllowed =
                    maxPerDay <= 0 || perDay.getOrDefault(captureDate, 0) < maxPerDay;
            boolean yearAllowed =
                    maxPerYear <= 0 || perYear.getOrDefault(captureDate.getYear(), 0) < maxPerYear;
            if (dayAllowed && yearAllowed) {
                chosenIds.add(assetId);
                perDay.merge(captureDate, 1, Integer::sum);
                perYear.merge(captureDate.getYear(), 1, Integer::sum);
            }
        }

        if (chosenIds.size() < batchSize) {
            for (ScoredAsset scored : ranked) {
                if (chosenIds.size() >= batchSize) {
                    break;
                }
                chosenIds.add(scored.asset().id());
            }
        }
        return ranked.stream()
                .filter(scored -> chosenIds.contains(scored.asset().id()))
                .toList();
    }
}
