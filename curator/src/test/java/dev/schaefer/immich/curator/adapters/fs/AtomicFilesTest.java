package dev.schaefer.immich.curator.adapters.fs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
