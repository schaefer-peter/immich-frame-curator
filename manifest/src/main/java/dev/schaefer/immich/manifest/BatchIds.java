package dev.schaefer.immich.manifest;

import java.util.regex.Pattern;

/**
 * Batch IDs are used as file and directory name segments in staging and results. They must stay a
 * single safe path segment with no separators or traversal components.
 */
public final class BatchIds {

    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]*");

    private BatchIds() {
    }

    public static String requireSafe(String batchId) {
        if (batchId == null || batchId.isBlank()) {
            throw new IllegalArgumentException("batchId must not be blank");
        }
        if (batchId.contains("..")
                || batchId.indexOf('/') >= 0
                || batchId.indexOf('\\') >= 0
                || batchId.indexOf('\0') >= 0
                || !SAFE_SEGMENT.matcher(batchId).matches()) {
            throw new IllegalArgumentException("Unsafe batchId: " + batchId);
        }
        return batchId;
    }
}
