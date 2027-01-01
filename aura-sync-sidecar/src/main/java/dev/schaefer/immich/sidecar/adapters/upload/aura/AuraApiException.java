package dev.schaefer.immich.sidecar.adapters.upload.aura;

public final class AuraApiException extends RuntimeException {

    private final boolean retryable;

    public AuraApiException(String message) {
        this(message, null, false);
    }

    public AuraApiException(String message, Throwable cause) {
        this(message, cause, false);
    }

    public AuraApiException(String message, boolean retryable) {
        this(message, null, retryable);
    }

    private AuraApiException(String message, Throwable cause, boolean retryable) {
        super(message, cause);
        this.retryable = retryable;
    }

    public boolean retryable() {
        return retryable;
    }

    public static AuraApiException retryable(String message) {
        return new AuraApiException(message, true);
    }
}
