package dev.schaefer.immich.manifest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Shared staged-file path confinement for the manifest writer/reader and sidecar readers. Paths are
 * always relative to staging, contain no "..", and are confined to staging even after resolving
 * symlinks.
 */
public final class StagedFiles {

    private StagedFiles() {
    }

    public static Path resolveRelative(Path stagingDirectory, String stagedFile) {
        Objects.requireNonNull(stagingDirectory, "stagingDirectory");
        if (stagedFile == null || stagedFile.isBlank()) {
            throw new IllegalArgumentException("Manifest item stagedFile must not be blank");
        }
        if (stagedFile.contains("..")) {
            throw new IllegalArgumentException(
                    "Manifest item stagedFile must not contain '..': " + stagedFile);
        }
        Path relative;
        try {
            relative = Path.of(stagedFile);
        } catch (InvalidPathException failure) {
            throw new IllegalArgumentException("Invalid stagedFile: " + stagedFile, failure);
        }
        if (relative.isAbsolute()) {
            throw new IllegalArgumentException(
                    "Manifest item stagedFile must be relative: " + stagedFile);
        }
        Path base = stagingDirectory.toAbsolutePath().normalize();
        Path resolved = base.resolve(relative).normalize();
        if (!resolved.startsWith(base)) {
            throw new IllegalArgumentException(
                    "Manifest item stagedFile resolves outside staging directory: " + stagedFile);
        }
        return resolved;
    }

    public static Path resolveExistingFile(Path stagingDirectory, String stagedFile) {
        Path resolved = resolveRelative(stagingDirectory, stagedFile);
        if (!Files.isRegularFile(resolved)) {
            throw new IllegalArgumentException(
                    "Staged file does not exist or is not a regular file: " + resolved);
        }
        Path baseReal;
        Path fileReal;
        try {
            baseReal = stagingDirectory.toRealPath();
            fileReal = resolved.toRealPath();
        } catch (IOException failure) {
            throw new IllegalArgumentException("Failed to resolve staged file: " + resolved, failure);
        }
        if (!fileReal.startsWith(baseReal)) {
            throw new IllegalArgumentException(
                    "Manifest item stagedFile resolves outside staging directory after resolving symlinks: "
                            + stagedFile);
        }
        return fileReal;
    }
}
