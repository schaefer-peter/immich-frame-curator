package dev.schaefer.immich.sidecar.adapters.upload;

import dev.schaefer.immich.sidecar.adapters.upload.aura.AuraApiConfig;
import dev.schaefer.immich.sidecar.adapters.upload.aura.DefaultAuraS3Uploader;
import dev.schaefer.immich.sidecar.adapters.upload.aura.JdkAuraHttpClient;
import dev.schaefer.immich.sidecar.application.Sleeper;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;

@ApplicationScoped
public class UploadPortFactory {

    public static final String AURA_API = AuraApiUploadAdapter.NAME;
    public static final String MANUAL_EXPORT = ManualExportUploadAdapter.NAME;
    public static final String DRY_RUN = DryRunUploadAdapter.NAME;

    private static final String ALLOWED = AURA_API + ", " + MANUAL_EXPORT + ", " + DRY_RUN;

    private final Path exportDir;
    private final SidecarConfig config;

    /**
     * Convenience constructor for tests and non-CDI wiring that does not use manual export. The
     * production configuration is injected from {@link SidecarConfig}.
     */
    public UploadPortFactory() {
        this(Path.of("export"), null);
    }

    public UploadPortFactory(Path exportDir) {
        this(exportDir, null);
    }

    @Inject
    public UploadPortFactory(SidecarConfig config) {
        this(Objects.requireNonNull(config, "config").exportDir(), config);
    }

    private UploadPortFactory(Path exportDir, SidecarConfig config) {
        this.exportDir = Objects.requireNonNull(exportDir, "exportDir");
        this.config = config;
    }

    public UploadPort create(Optional<String> configuredAdapter) {
        AdapterKind kind = AdapterKind.parse(configuredAdapter, ALLOWED);
        return switch (kind) {
            case DRY_RUN -> new DryRunUploadAdapter();
            case MANUAL_EXPORT -> new ManualExportUploadAdapter(exportDir);
            case AURA_API -> createAuraApi();
        };
    }

    private enum AdapterKind {
        AURA_API(UploadPortFactory.AURA_API),
        MANUAL_EXPORT(UploadPortFactory.MANUAL_EXPORT),
        DRY_RUN(UploadPortFactory.DRY_RUN);

        private final String id;

        AdapterKind(String id) {
            this.id = id;
        }

        private static AdapterKind parse(Optional<String> configuredAdapter, String allowed) {
            String adapter = configuredAdapter == null ? null : configuredAdapter.orElse(null);
            if (adapter == null || adapter.isBlank()) {
                throw new IllegalArgumentException(
                        "Upload adapter must be configured explicitly via sidecar.adapter (SIDECAR_ADAPTER); "
                                + "allowed values: " + allowed);
            }
            for (AdapterKind kind : values()) {
                if (kind.id.equals(adapter)) {
                    return kind;
                }
            }
            throw new IllegalArgumentException(
                    "Unsupported upload adapter '" + adapter + "'; allowed values: " + allowed);
        }
    }

    private UploadPort createAuraApi() {
        if (config == null) {
            throw new IllegalArgumentException(
                    "Upload adapter '" + AURA_API + "' requires Aura configuration (SidecarConfig); "
                            + "no fallback is performed.");
        }
        AuraApiConfig auraConfig;
        try {
            auraConfig = AuraApiConfig.from(config);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException(
                    "Upload adapter '" + AURA_API + "' configuration error: " + failure.getMessage()
                            + "; no fallback is performed.",
                    failure);
        }
        long removalDelayMs =
                config.upload() == null ? 0L : config.upload().delayBetweenAssetsMs();
        return new AuraApiUploadAdapter(
                auraConfig,
                new JdkAuraHttpClient(),
                new DefaultAuraS3Uploader(),
                removalDelayMs,
                Sleeper.system());
    }
}
