package dev.schaefer.immich.sidecar.domain;

public final class ErrorMessages {

    private ErrorMessages() {
    }

    public static String message(Throwable failure) {
        if (failure == null) {
            return "unknown error";
        }
        String message = failure.getMessage();
        return message == null || message.isBlank() ? failure.getClass().getSimpleName() : message;
    }
}
