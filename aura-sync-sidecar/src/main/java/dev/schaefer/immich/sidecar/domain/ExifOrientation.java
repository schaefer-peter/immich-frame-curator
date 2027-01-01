package dev.schaefer.immich.sidecar.domain;

import java.awt.geom.AffineTransform;
import java.util.Arrays;

/**
 * EXIF orientation values 1..8 mapped to dimension swapping and pixel transforms for baking
 * rotation/mirroring into the prepared image.
 */
public enum ExifOrientation {
    NORMAL(1, false),
    FLIP_HORIZONTAL(2, false),
    ROTATE_180(3, false),
    FLIP_VERTICAL(4, false),
    TRANSPOSE(5, true),
    ROTATE_90_CW(6, true),
    TRANSVERSE(7, true),
    ROTATE_270_CW(8, true);

    private final int exifValue;
    private final boolean swapsDimensions;

    ExifOrientation(int exifValue, boolean swapsDimensions) {
        this.exifValue = exifValue;
        this.swapsDimensions = swapsDimensions;
    }

    public int exifValue() {
        return exifValue;
    }

    public boolean swapsDimensions() {
        return swapsDimensions;
    }

    public static ExifOrientation fromExifValue(int value) {
        return Arrays.stream(values())
                .filter(orientation -> orientation.exifValue == value)
                .findFirst()
                .orElse(NORMAL);
    }

    public AffineTransform transform(int sourceWidth, int sourceHeight) {
        int orientedWidth = swapsDimensions ? sourceHeight : sourceWidth;
        int orientedHeight = swapsDimensions ? sourceWidth : sourceHeight;
        return switch (this) {
            case FLIP_HORIZONTAL -> translateAndScale(orientedWidth, 0, -1, 1);
            case ROTATE_180 -> translateAndRotate(orientedWidth, orientedHeight, Math.PI);
            case FLIP_VERTICAL -> translateAndScale(0, orientedHeight, 1, -1);
            case TRANSPOSE -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case ROTATE_90_CW -> translateAndRotate(orientedWidth, 0, Math.PI / 2);
            case TRANSVERSE -> new AffineTransform(0, -1, -1, 0, orientedWidth, orientedHeight);
            case ROTATE_270_CW -> translateAndRotate(0, orientedHeight, -Math.PI / 2);
            case NORMAL -> new AffineTransform();
        };
    }

    private static AffineTransform translateAndScale(
            double translateX, double translateY, double scaleX, double scaleY) {
        AffineTransform transform = new AffineTransform();
        transform.translate(translateX, translateY);
        transform.scale(scaleX, scaleY);
        return transform;
    }

    private static AffineTransform translateAndRotate(double translateX, double translateY, double radians) {
        AffineTransform transform = new AffineTransform();
        transform.translate(translateX, translateY);
        transform.rotate(radians);
        return transform;
    }
}
