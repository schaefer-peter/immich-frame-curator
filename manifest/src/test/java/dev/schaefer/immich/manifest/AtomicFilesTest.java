package dev.schaefer.immich.manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class AtomicFilesTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void replacesTargetAndLeavesNoTemporaryFiles() throws IOException {
        Path target = tempDir.resolve("nested/manifest.json");

        AtomicFiles.writeJson(target, Map.of("version", 1), objectMapper);
        AtomicFiles.writeJson(target, Map.of("version", 2), objectMapper);

        String content = Files.readString(target);
        assertTrue(content.contains("2"));
        try (var entries = Files.list(target.getParent())) {
            assertEquals(List.of(target), entries.toList());
        }
    }

    @Test
    void writesOperatorReadableFilesAndKeepsPrivateJsonOwnerOnly() throws IOException {
        assumeTrue(Files.getFileStore(tempDir).supportsFileAttributeView("posix"));

        Path json = tempDir.resolve("result.json");
        AtomicFiles.writeJson(json, Map.of("version", 1), objectMapper);
        assertEquals("rw-r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(json)));

        Path bytes = tempDir.resolve("export.jpg");
        AtomicFiles.writeBytes(bytes, new byte[] {1, 2, 3});
        assertEquals("rw-r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(bytes)));

        Path secret = tempDir.resolve("token.json");
        AtomicFiles.writePrivateJson(secret, Map.of("token", "secret"), objectMapper);
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(secret)));
    }

    @Test
    void failedReplacementKeepsExistingTargetAndRemovesTemporaryFile() throws IOException {
        Path target = tempDir.resolve("manifest.json");
        Files.createDirectory(target);
        Path existingChild = target.resolve("keep.txt");
        Files.writeString(existingChild, "keep");

        assertThrows(IOException.class, () -> AtomicFiles.writeJson(target, Map.of("version", 2), objectMapper));

        assertTrue(Files.isDirectory(target));
        assertEquals("keep", Files.readString(existingChild));
        try (var entries = Files.list(tempDir)) {
            assertEquals(List.of(target), entries.toList());
        }
    }
}
