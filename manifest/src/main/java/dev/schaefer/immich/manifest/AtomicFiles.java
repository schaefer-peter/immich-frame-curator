package dev.schaefer.immich.manifest;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.ObjectMapper;

public final class AtomicFiles {

    private static final Set<PosixFilePermission> OPERATOR_READABLE_PERMISSIONS =
            PosixFilePermissions.fromString("rw-r--r--");
    private static final Set<PosixFilePermission> OWNER_ONLY_PERMISSIONS =
            PosixFilePermissions.fromString("rw-------");

    private AtomicFiles() {
    }

    public static void writeJson(Path target, Object value, ObjectMapper objectMapper) throws IOException {
        writeJson(target, value, objectMapper, OPERATOR_READABLE_PERMISSIONS);
    }

    public static void writePrivateJson(Path target, Object value, ObjectMapper objectMapper)
            throws IOException {
        writeJson(target, value, objectMapper, OWNER_ONLY_PERMISSIONS);
    }

    private static void writeJson(
            Path target,
            Object value,
            ObjectMapper objectMapper,
            Set<PosixFilePermission> permissions)
            throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(objectMapper, "objectMapper");
        byte[] content = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(value);
        writeBytes(target, content, permissions);
    }

    public static void writeBytes(Path target, byte[] content) throws IOException {
        writeBytes(target, content, OPERATOR_READABLE_PERMISSIONS);
    }

    private static void writeBytes(
            Path target, byte[] content, Set<PosixFilePermission> permissions) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(content, "content");
        Path normalized = target.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        Path directory = parent != null ? parent : Path.of(".").toAbsolutePath().normalize();
        Files.createDirectories(directory);
        Path temporary = Files.createTempFile(directory, "." + normalized.getFileName() + "-", ".tmp");
        try {
            applyPermissions(temporary, permissions);
            try (FileChannel channel = FileChannel.open(
                    temporary, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            moveReplacing(temporary, normalized);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private static void applyPermissions(Path file, Set<PosixFilePermission> permissions) {
        try {
            Files.setPosixFilePermissions(file, permissions);
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX filesystem: keep the platform's default permissions.
        } catch (IOException ignored) {
            // Best effort on filesystems that reject POSIX permission updates.
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
