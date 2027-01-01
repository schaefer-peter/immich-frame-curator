package dev.schaefer.immich.sidecar.adapters.upload.aura;

public final class AuraHttpStatuses {

    private AuraHttpStatuses() {
    }

    public static boolean isRetryable(int statusCode) {
        return statusCode == 429 || (statusCode >= 500 && statusCode <= 599);
    }
}
