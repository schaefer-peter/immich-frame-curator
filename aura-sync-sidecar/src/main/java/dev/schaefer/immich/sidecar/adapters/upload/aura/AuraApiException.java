package dev.schaefer.immich.sidecar.adapters.upload.aura;

public final class AuraApiException extends RuntimeException {

    public AuraApiException(String message) {
        super(message);
    }

    public AuraApiException(String message, Throwable cause) {
        super(message, cause);
    }
}
