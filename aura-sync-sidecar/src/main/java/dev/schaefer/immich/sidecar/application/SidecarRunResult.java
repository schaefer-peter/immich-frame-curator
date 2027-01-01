package dev.schaefer.immich.sidecar.application;

import dev.schaefer.immich.manifest.BatchResult;
import java.util.Objects;

public record SidecarRunResult(BatchResult result, boolean skipped) {

    public static final int EXIT_SUCCESS = 0;
    public static final int EXIT_FATAL = 1;
    public static final int EXIT_PARTIAL = 2;

    public SidecarRunResult {
        Objects.requireNonNull(result, "result");
    }

    public int exitCode() {
        if (result.status() == null) {
            return EXIT_FATAL;
        }
        return switch (result.status()) {
            case SUCCESS, DISCARDED -> EXIT_SUCCESS;
            case PARTIAL -> EXIT_PARTIAL;
            case FAILED -> EXIT_FATAL;
        };
    }
}
