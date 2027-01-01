package dev.schaefer.immich.sidecar.ports;

import dev.schaefer.immich.sidecar.domain.SidecarState;

public interface SidecarStateStore {

    SidecarState load();

    void save(SidecarState state);
}
