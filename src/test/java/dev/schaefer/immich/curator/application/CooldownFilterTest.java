package dev.schaefer.immich.curator.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CooldownFilterTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-22T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void skipsAssetsInsideCooldownAndReenablesThemAfterExpiry() {
        Instant now = CLOCK.instant();
        CooldownFilter filter = new CooldownFilter(30);
        CuratorState state = new CuratorState(
                Map.of(
                        "recent", now.minus(Duration.ofDays(10)),
                        "expired", now.minus(Duration.ofDays(30))),
                List.of(),
                List.of());

        List<ScoredAsset> result = filter.filterAvailable(
                state,
                List.of(scored("recent", now), scored("expired", now), scored("new", now)),
                now);

        assertEquals(List.of("expired", "new"), result.stream().map(scored -> scored.asset().id()).toList());
        assertTrue(filter.isCoolingDown(state.lastShownAt().get("recent"), now));
        assertFalse(filter.isCoolingDown(state.lastShownAt().get("expired"), now));
    }

    private static ScoredAsset scored(String id, Instant takenAt) {
        ImmichAsset asset = new ImmichAsset(id, "IMAGE", id + ".jpg", takenAt, false, false, false, 4000, 3000);
        return new ScoredAsset(asset, 1.0);
    }
}
