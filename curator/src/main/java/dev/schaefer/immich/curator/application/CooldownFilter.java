package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

@ApplicationScoped
public class CooldownFilter implements CooldownPolicy {

    private final Duration cooldown;

    @Inject
    public CooldownFilter(CuratorConfig config) {
        this(config.cooldownDays());
    }

    public CooldownFilter(int cooldownDays) {
        if (cooldownDays < 0) {
            throw new IllegalArgumentException("cooldownDays must not be negative");
        }
        this.cooldown = Duration.ofDays(cooldownDays);
    }

    @Override
    public List<ScoredAsset> filterAvailable(CuratorState state, List<ScoredAsset> candidates, Instant now) {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(now, "now");
        return candidates.stream()
                .filter(scored -> !isCoolingDown(state.lastShownAt().get(scored.asset().id()), now))
                .toList();
    }

    public boolean isCoolingDown(Instant lastShownAt, Instant now) {
        Objects.requireNonNull(now, "now");
        if (lastShownAt == null || cooldown.isZero()) {
            return false;
        }
        return now.isBefore(lastShownAt.plus(cooldown));
    }
}
