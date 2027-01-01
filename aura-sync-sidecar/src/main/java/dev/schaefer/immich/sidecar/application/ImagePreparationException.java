package dev.schaefer.immich.sidecar.application;

public class ImagePreparationException extends RuntimeException {

    public ImagePreparationException(String message) {
        super(message);
    }

    public ImagePreparationException(String message, Throwable cause) {
        super(message, cause);
    }
}
