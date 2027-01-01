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
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

@QuarkusMain
public class SidecarMain implements QuarkusApplication {

    private static final String USAGE =
            "Usage: aura-sync-sidecar (configure SIDECAR_STAGING_DIR, SIDECAR_STATE_DIR and SIDECAR_ADAPTER)";
    private static final String REDACTED = "***REDACTED***";
    private static final String RUN_LOCK_DIRECTORY = "sidecar";
    private static final String RUN_LOCK_FILE = "run.lock";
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
        List<String> secrets = collectSecrets();
        RunLock runLock;
        try {
            runLock = acquireRunLock();
        } catch (RuntimeException failure) {
            err.println("Sidecar lock error: " + formatFailure(failure, secrets));
            return SidecarRunResult.EXIT_FATAL;
        }
        try {
            UploadPort uploadPort;
            try {
                uploadPort = uploadPortFactory.create(config.adapter());
            } catch (RuntimeException failure) {
                err.println("Sidecar configuration error: " + formatFailure(failure, secrets));
                return SidecarRunResult.EXIT_FATAL;
            }
            try {
                SidecarRunResult runResult = sidecarService.run(config.stagingDir(), uploadPort);
                printSummary(uploadPort.adapterName(), runResult);
                return runResult.exitCode();
            } catch (RuntimeException failure) {
                err.println("Sidecar run failed: " + formatFailure(failure, secrets));
                return SidecarRunResult.EXIT_FATAL;
            }
        } finally {
            runLock.close();
        }
    }

    private RunLock acquireRunLock() {
        Path lockDir = config.stateDir().toAbsolutePath().normalize().resolve(RUN_LOCK_DIRECTORY);
        Path lockFile = lockDir.resolve(RUN_LOCK_FILE);
        try {
            Files.createDirectories(lockDir);
            FileChannel channel = FileChannel.open(
                    lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            FileLock lock;
            try {
                lock = channel.tryLock();
            } catch (OverlappingFileLockException unavailable) {
                lock = null;
            }
            if (lock == null) {
                channel.close();
                throw new IllegalStateException(
                        "Another sidecar run is already in progress (lock held: " + lockFile + ")");
            }
            return new RunLock(channel, lock);
        } catch (IOException failure) {
            throw new UncheckedIOException(
                    "Failed to acquire sidecar run lock " + lockFile, failure);
        }
    }

    private List<String> collectSecrets() {
        Set<String> secrets = new LinkedHashSet<>();
        addSecret(secrets, System.getenv("AURA_AUTH_TOKEN"));
        addSecret(secrets, System.getenv("AURA_PASSWORD"));
        addSecret(secrets, System.getenv("AURA_EMAIL"));
        addSecret(secrets, System.getenv("AURA_USER_ID"));
        try {
            SidecarConfig.Aura aura = config.aura();
            if (aura != null) {
                addSecret(secrets, aura.authToken());
                addSecret(secrets, aura.userId());
                SidecarConfig.Aura.Login login = aura.login();
                if (login != null) {
                    addSecret(secrets, login.password());
                    addSecret(secrets, login.email());
                }
            }
        } catch (RuntimeException ignored) {
            // Best effort redaction if configuration itself is partially invalid.
        }
        return secrets.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    private static void addSecret(Set<String> secrets, Optional<String> value) {
        if (value != null) {
            addSecret(secrets, value.orElse(null));
        }
    }

    private static void addSecret(Set<String> secrets, String value) {
        if (value != null && !value.isBlank()) {
            secrets.add(value);
        }
    }

    private static String formatFailure(Throwable failure, List<String> secrets) {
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
        String formatted = builder.toString();
        for (String secret : secrets) {
            formatted = formatted.replace(secret, REDACTED);
        }
        return formatted;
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
