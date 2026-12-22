package dev.schaefer.immich.curator;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import dev.schaefer.immich.curator.adapters.immich.ImmichApiClient;
import dev.schaefer.immich.curator.adapters.immich.ImmichRestAssetSource;
import dev.schaefer.immich.curator.application.SeasonalCuratorService;
import dev.schaefer.immich.curator.application.SeasonalWindowFilter;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.junit.jupiter.api.Test;

@QuarkusTest
class QuarkusConfigSmokeTest {

    @Inject
    @RestClient
    ImmichApiClient client;

    @Inject
    ImmichRestAssetSource source;

    @Inject
    SeasonalWindowFilter filter;

    @Inject
    SeasonalCuratorService curatorService;

    @Test
    void wiresImmichClientConfigAndCurationService() {
        assertNotNull(client);
        assertNotNull(source);
        assertNotNull(filter);
        assertNotNull(curatorService);
    }
}
