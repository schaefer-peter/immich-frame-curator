package dev.schaefer.immich.curator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.curator.adapters.immich.ImmichApiClient;
import dev.schaefer.immich.curator.adapters.immich.ImmichRestAssetSource;
import dev.schaefer.immich.curator.application.SeasonalCuratorService;
import dev.schaefer.immich.curator.application.SeasonalWindowFilter;
import dev.schaefer.immich.curator.config.BatchLifecycleConfig;
import dev.schaefer.immich.curator.config.CuratorConfig;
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

    @Inject
    CuratorConfig curatorConfig;

    @Inject
    BatchLifecycleConfig batchLifecycleConfig;

    @Test
    void wiresImmichClientConfigAndCurationService() {
        assertNotNull(client);
        assertNotNull(source);
        assertNotNull(filter);
        assertNotNull(curatorService);
    }

    @Test
    void exposesBatchLifecycleDefaults() {
        assertTrue(batchLifecycleConfig.sidecarResultsDir().isEmpty());
        assertEquals(1, batchLifecycleConfig.stagingRetention());
    }

    @Test
    void exposesFrameResolutionDefaults() {
        assertEquals(800, curatorConfig.minWidth().orElseThrow());
        assertEquals(600, curatorConfig.minHeight().orElseThrow());
        assertEquals(1600, curatorConfig.preferredWidth());
        assertEquals(1200, curatorConfig.preferredHeight());
        assertEquals("replace-tracked", curatorConfig.cleanupPolicy());
    }
}
