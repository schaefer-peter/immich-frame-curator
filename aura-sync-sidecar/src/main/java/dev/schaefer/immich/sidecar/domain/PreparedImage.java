package dev.schaefer.immich.sidecar.domain;

import java.util.Objects;

public final class PreparedImage {

    private final byte[] bytes;
    private final String contentType;
    private final int width;
    private final int height;

    public PreparedImage(byte[] bytes, String contentType, int width, int height) {
        this.bytes = Objects.requireNonNull(bytes, "bytes").clone();
        Objects.requireNonNull(contentType, "contentType");
        if (contentType.isBlank()) {
            throw new IllegalArgumentException("contentType must not be blank");
        }
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("Image dimensions must not be negative");
        }
        this.contentType = contentType;
        this.width = width;
        this.height = height;
    }

    public byte[] bytes() {
        return bytes.clone();
    }

    public String contentType() {
        return contentType;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int size() {
        return bytes.length;
    }
}
