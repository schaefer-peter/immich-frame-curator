package dev.schaefer.immich.sidecar;

import dev.schaefer.immich.manifest.BatchResultItem;
import dev.schaefer.immich.manifest.ItemStatus;
import dev.schaefer.immich.sidecar.adapters.upload.UploadPortFactory;
import dev.schaefer.immich.sidecar.application.SidecarRunResult;
import dev.schaefer.immich.sidecar.application.SidecarService;
import dev.schaefer.immich.sidecar.config.SecretRedactor;
import dev.schaefer.immich.sidecar.config.SidecarConfig;
import dev.schaefer.immich.sidecar.config.SidecarStateLayout;
import dev.schaefer.immich.sidecar.ports.UploadPort;
import io.quarkus.runtime.QuarkusApplication;
import io.quarkus.runtime.annotations.QuarkusMain;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import org.jboss.logging.Logger;

@QuarkusMain
public class SidecarMain implements QuarkusApplication {

    private static final Logger LOG = Logger.getLogger(SidecarMain.class);
    private static final String USAGE =
            "Usage: aura-sync-sidecar (configure SIDECAR_STAGING_DIR, SIDECAR_STATE_DIR and SIDECAR_ADAPTER)";
    private static final int MAX_CAUSE_DEPTH = 10;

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
        SecretRedactor redactor = SecretRedactor.fromConfig(config);
        RunLock runLock;
        try {
            runLock = acquireRunLock();
        } catch (RuntimeException failure) {
            return fail("Sidecar lock error", failure, redactor);
        }
        try {
            UploadPort uploadPort;
            try {
                uploadPort = uploadPortFactory.create(config.adapter());
            } catch (RuntimeException failure) {
                return fail("Sidecar configuration error", failure, redactor);
            }
            try {
                SidecarRunResult runResult = sidecarService.run(config.stagingDir(), uploadPort);
                printSummary(uploadPort.adapterName(), runResult);
                return runResult.exitCode();
            } catch (RuntimeException failure) {
                return fail("Sidecar run failed", failure, redactor);
            }
        } finally {
            runLock.close();
        }
    }

    private int fail(String context, Throwable failure, SecretRedactor redactor) {
        err.println(context + ": " + formatFailure(failure, redactor));
        if (LOG.isDebugEnabled()) {
            LOG.debugf(
                    "Sidecar failure stack trace (%s): %s",
                    context,
                    formatStackTrace(failure, redactor));
        }
        return SidecarRunResult.EXIT_FATAL;
    }

    static String formatStackTrace(Throwable failure, SecretRedactor redactor) {
        StringWriter writer = new StringWriter();
        PrintWriter printWriter = new PrintWriter(writer);
        failure.printStackTrace(printWriter);
        printWriter.flush();
        return redactor.redact(writer.toString());
    }

    private RunLock acquireRunLock() {
        Path lockFile = SidecarStateLayout.runLockFile(config.stateDir());
        FileChannel channel = null;
        try {
            Files.createDirectories(SidecarStateLayout.sidecarDirectory(config.stateDir()));
            channel = FileChannel.open(
                    lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException unavailable) {
                lock = null;
            }
            if (lock == null) {
                throw new IllegalStateException(
                        "Another sidecar run is already in progress (lock held: " + lockFile + ")");
            }
            RunLock runLock = new RunLock(channel, lock);
            channel = null;
            return runLock;
        } catch (IOException failure) {
            throw new UncheckedIOException(
                    "Failed to acquire sidecar run lock " + lockFile, failure);
        } finally {
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // Best effort cleanup on failed lock acquisition.
                }
            }
        }
    }

    private static String formatFailure(Throwable failure, SecretRedactor redactor) {
        StringBuilder builder = new StringBuilder();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = failure;
        int depth = 0;
        while (current != null && depth < MAX_CAUSE_DEPTH && seen.add(current)) {
            if (depth > 0) {
                builder.append("\n  caused by: ");
            }
            builder.append(current.getClass().getName());
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                builder.append(": ").append(message);
            }
            current = current.getCause();
            depth++;
        }
        return redactor.redact(builder.toString());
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

    private static final class RunLock implements AutoCloseable {

        private final FileChannel channel;
        private final FileLock lock;

        private RunLock(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        @Override
        public void close() {
            try {
                lock.release();
            } catch (IOException ignored) {
                // The channel close below also releases the OS lock.
            } finally {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // Best effort cleanup on exit.
                }
            }
        }
    }
}
