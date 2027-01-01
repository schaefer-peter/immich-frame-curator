package dev.schaefer.immich.curator.application;

import dev.schaefer.immich.curator.domain.ScoredAsset;
import java.util.List;

public interface Deduplicator {

    List<ScoredAsset> deduplicate(List<ScoredAsset> candidates);
}
