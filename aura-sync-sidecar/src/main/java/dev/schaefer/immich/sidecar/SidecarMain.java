package dev.schaefer.immich.sidecar;

import dev.schaefer.immich.manifest.BatchResultItem;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.sidecar.adapters.upload.UploadPortFactory;
import dev.schaefer.immich.sidecar.application.SidecarRunResult;
import dev.schaefer.immich.sidecar.application.SidecarService;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;
import jakarta.inject.Inject;
import java.io.PrintStream;
import java.util.Objects;

@QuarkusMain
public class SidecarMain implements QuarkusApplication {

    private static final String USAGE =
            "Usage: aura-sync-sidecar (configure SIDECAR_STAGING_DIR, SIDECAR_STATE_DIR and SIDECAR_ADAPTER)";

    private final SidecarConfig config;
    private final SidecarService sidecarService;
    private final UploadPortFactory uploadPortFactory;
    private final PrintStream out;
    private final PrintStream err;

    @Inject
    public SidecarMain(
            SidecarConfig config,
            SidecarService sidecarService,
            UploadPortFactory uploadPortFactory) {
        this(config, sidecarService, uploadPortFactory, System.out, System.err);
    }

    SidecarMain(
            SidecarConfig config,
            SidecarService sidecarService,
            UploadPortFactory uploadPortFactory,
            PrintStream out,
            PrintStream err) {
        this.config = Objects.requireNonNull(config, "config");
        this.sidecarService = Objects.requireNonNull(sidecarService, "sidecarService");
        this.uploadPortFactory = Objects.requireNonNull(uploadPortFactory, "uploadPortFactory");
        this.out = Objects.requireNonNull(out, "out");
        this.err = Objects.requireNonNull(err, "err");
    }

    @Override
    public int run(String... args) {
        if (args != null && args.length > 0) {
            err.println("Unknown argument: " + String.join(" ", args));
            err.println(USAGE);
            return SidecarRunResult.EXIT_FATAL;
        }
        UploadPort uploadPort;
        try {
            uploadPort = uploadPortFactory.create(config.adapter());
        } catch (RuntimeException failure) {
            err.println("Sidecar configuration error: " + failure.getMessage());
            return SidecarRunResult.EXIT_FATAL;
        }
        try {
            SidecarRunResult runResult = sidecarService.run(config.stagingDir(), uploadPort);
            printSummary(uploadPort.adapterName(), runResult);
            return runResult.exitCode();
        } catch (RuntimeException failure) {
            err.println("Sidecar run failed: " + failure.getMessage());
            return SidecarRunResult.EXIT_FATAL;
        }
    }

    private void printSummary(String adapterName, SidecarRunResult runResult) {
        long uploaded = countItems(runResult, ItemStatus.UPLOADED);
        long skipped = countItems(runResult, ItemStatus.SKIPPED);
        long failed = countItems(runResult, ItemStatus.FAILED);
        out.println("Adapter: " + adapterName);
        out.println("Batch: " + runResult.result().batchId());
        out.println("Skipped: " + runResult.skipped());
        out.println("Status: " + runResult.result().status().value());
        out.println("Cleanup: " + runResult.result().cleanupStatus().value());
        if (runResult.result().cleanupError() != null) {
            out.println("Cleanup error: " + runResult.result().cleanupError());
        }
        out.printf(
                "Items: %d (uploaded=%d, skipped=%d, failed=%d)%n",
                runResult.result().items().size(),
                uploaded,
                skipped,
                failed);
    }

    private static long countItems(SidecarRunResult runResult, ItemStatus status) {
        return runResult.result().items().stream()
                .map(BatchResultItem::status)
                .filter(status::equals)
                .count();
    }
}
