package dev.schaefer.immich.curator.ports;

import dev.schaefer.immich.curator.domain.CuratorState;

public interface CuratorStateStore {

    CuratorState load();

    void save(CuratorState state, boolean dryRun);
}
