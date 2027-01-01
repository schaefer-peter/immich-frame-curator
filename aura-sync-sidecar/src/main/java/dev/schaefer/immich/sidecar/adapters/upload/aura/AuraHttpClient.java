package dev.schaefer.immich.sidecar.adapters.upload.aura;

public interface AuraHttpClient {

    AuraHttpResponse send(AuraHttpRequest request);
}
