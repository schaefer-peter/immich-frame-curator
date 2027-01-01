package dev.schaefer.immich.sidecar.config;

import dev.schaefer.immich.sidecar.application.Sleeper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

@ApplicationScoped
public class SidecarSleeperProducer {

    @Produces
    @Singleton
    public Sleeper sleeper() {
        return Sleeper.system();
    }
}
