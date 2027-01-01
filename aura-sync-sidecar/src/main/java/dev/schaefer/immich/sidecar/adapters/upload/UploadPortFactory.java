package dev.schaefer.immich.sidecar.adapters.upload;

import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

@ApplicationScoped
public class UploadPortFactory {

    public static final String AURA_API = "aura-api";
    public static final String MANUAL_EXPORT = "manual-export";
    public static final String DRY_RUN = "dry-run";

    private static final String ALLOWED = AURA_API + ", " + MANUAL_EXPORT + ", " + DRY_RUN;

    private final Path exportDir;

    /**
     * Convenience constructor for tests and non-CDI wiring that does not use manual export. The
     * production export directory is injected from {@link SidecarConfig#exportDir()} (default
     * {@code /export}).
     */
    public UploadPortFactory() {
        this(Path.of("export"));
    }

    public UploadPortFactory(Path exportDir) {
        this.exportDir = Objects.requireNonNull(exportDir, "exportDir");
    }

    @Inject
    public UploadPortFactory(SidecarConfig config) {
        this(Objects.requireNonNull(config, "config").exportDir());
    }

    public UploadPort create(Optional<String> configuredAdapter) {
        String adapter = configuredAdapter == null ? null : configuredAdapter.orElse(null);
        if (adapter == null || adapter.isBlank()) {
            throw new IllegalArgumentException(
                    "Upload adapter must be configured explicitly via sidecar.adapter (SIDECAR_ADAPTER); "
                            + "allowed values: " + ALLOWED);
        }
        return switch (adapter) {
            case DRY_RUN -> new DryRunUploadAdapter();
            case MANUAL_EXPORT -> new ManualExportUploadAdapter(exportDir);
            case AURA_API -> throw notImplemented(AURA_API);
            default -> throw new IllegalArgumentException(
                    "Unsupported upload adapter '" + adapter + "'; allowed values: " + ALLOWED);
        };
    }

    private static IllegalArgumentException notImplemented(String adapter) {
        return new IllegalArgumentException(
                "Upload adapter '" + adapter + "' is not implemented in this build; "
                        + "no fallback is performed. Configure SIDECAR_ADAPTER=manual-export or dry-run explicitly.");
    }
}
