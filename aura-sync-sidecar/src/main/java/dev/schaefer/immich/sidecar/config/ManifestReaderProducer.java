package dev.schaefer.immich.sidecar.config;

import dev.schaefer.immich.manifest.ManifestReader;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class ManifestReaderProducer {

    @Produces
    @ApplicationScoped
    public ManifestReader manifestReader(ObjectMapper objectMapper) {
        return new ManifestReader(objectMapper);
    }
}
