package dev.schaefer.immich.sidecar.application;

@FunctionalInterface
public interface Sleeper {

    void sleep(long millis);

    static Sleeper system() {
        return millis -> {
            if (millis <= 0) {
                return;
            }
            try {
                Thread.sleep(millis);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for upload retry", failure);
            }
        };
    }
}
