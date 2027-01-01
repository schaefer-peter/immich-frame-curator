package dev.schaefer.immich.sidecar.domain;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.UUID;

public final class LocalIdentifiers {

    private static final UUID NAMESPACE =
            UUID.fromString("6ba7b810-9dad-11d1-80b4-00c04fd430c8");

    private LocalIdentifiers() {
    }

    public static String forAsset(String sinkId, String assetId) {
        String sink = requireText(sinkId, "sinkId");
        String asset = requireText(assetId, "assetId");
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-1 is unavailable", failure);
        }
        digest.update(toBytes(NAMESPACE));
        digest.update((sink + ":" + asset).getBytes(StandardCharsets.UTF_8));
        byte[] hash = digest.digest();
        hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
        hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
        return toHexWithDashes(hash);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    private static byte[] toBytes(UUID uuid) {
        ByteBuffer buffer = ByteBuffer.allocate(16);
        buffer.putLong(uuid.getMostSignificantBits());
        buffer.putLong(uuid.getLeastSignificantBits());
        return buffer.array();
    }

    private static String toHexWithDashes(byte[] bytes) {
        StringBuilder hex = new StringBuilder(36);
        for (int i = 0; i < 16; i++) {
            if (i == 4 || i == 6 || i == 8 || i == 10) {
                hex.append('-');
            }
            hex.append(Character.forDigit((bytes[i] >> 4) & 0xf, 16));
            hex.append(Character.forDigit(bytes[i] & 0xf, 16));
        }
        return hex.toString();
    }
}
