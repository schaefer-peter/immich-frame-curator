package dev.schaefer.immich.manifest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import tools.jackson.databind.ObjectMapper;

@ApplicationScoped
public class ManifestWriter {

    private static final String MANIFEST_FILE = "manifest.json";
    private static final String TEMP_FILE = "manifest.json.tmp";

    private final ObjectMapper objectMapper;

    @Inject
    public ManifestWriter(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    public ManifestWriter() {
        this(new ObjectMapper());
    }

    public void write(Path stagingDir, Manifest manifest) throws IOException {
        Objects.requireNonNull(stagingDir, "stagingDir");
        Objects.requireNonNull(manifest, "manifest");
        if (manifest.dryRun()) {
            throw new IllegalArgumentException("Cannot write manifest for a dry run");
        }
        if (!Manifest.SINK_ID.equals(manifest.sinkId())) {
            throw new IllegalArgumentException(
                    "Manifest sinkId must be " + Manifest.SINK_ID + ": " + manifest.sinkId());
        }
        Path base = stagingDir.toAbsolutePath().normalize();
        validateStagedFiles(base, manifest);
        Files.createDirectories(base);
        Path tempFile = base.resolve(TEMP_FILE);
        Path manifestFile = base.resolve(MANIFEST_FILE);
        try {
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(tempFile.toFile(), manifest);
            try {
                Files.move(
                        tempFile,
                        manifestFile,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tempFile, manifestFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    public static String sha256Hex(Path file) throws IOException {
        Objects.requireNonNull(file, "file");
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void validateStagedFiles(Path base, Manifest manifest) {
        for (ManifestItem item : manifest.items()) {
            if (item == null) {
                throw new IllegalArgumentException("Manifest item must not be null");
            }
            String stagedFile = item.stagedFile();
            if (stagedFile == null || stagedFile.isBlank()) {
                throw new IllegalArgumentException("stagedFile must not be blank");
            }
            if (stagedFile.contains("..")) {
                throw new IllegalArgumentException("stagedFile must not contain '..': " + stagedFile);
            }
            Path relative;
            try {
                relative = Path.of(stagedFile);
            } catch (InvalidPathException failure) {
                throw new IllegalArgumentException("Invalid stagedFile: " + stagedFile, failure);
            }
            if (relative.isAbsolute()) {
                throw new IllegalArgumentException("stagedFile must be relative: " + stagedFile);
            }
            Path resolved = base.resolve(relative).normalize();
            if (!resolved.startsWith(base)) {
                throw new IllegalArgumentException(
                        "stagedFile resolves outside staging directory: " + stagedFile);
            }
        }
    }
}
