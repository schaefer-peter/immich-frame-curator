package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.domain.CuratorState;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import java.time.Instant;
import java.util.List;

public interface CooldownPolicy {

    List<ScoredAsset> filterAvailable(CuratorState state, List<ScoredAsset> candidates, Instant now);
}
