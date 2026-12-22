package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.domain.ScoredAsset;
import java.time.Instant;
import java.util.List;

public interface TimeWindowScorer {

    List<ScoredAsset> score(List<ImmichAsset> candidates, Instant now);
}
