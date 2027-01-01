package dev.schaefer.immich.sidecar.adapters.upload.aura;

import java.util.Locale;

/**
 * Rects are normalized "x,y,width,height" strings derived from the prepared image and the Aspen
 * 4:3 panel aspect ratio; the exact wire encoding is an assumption until the manual Aura spike
 * confirms it.
 */
public final class AuraCropGeometry {

    public static final double ASPEN_FRAME_ASPECT_RATIO = 4.0 / 3.0;

    private AuraCropGeometry() {
    }

    public static String centeredCropRect(int width, int height, double targetAspect) {
        if (width <= 0 || height <= 0) {
            return fullImageRect();
        }
        double imageAspect = (double) width / height;
        double cropX;
        double cropY;
        double cropWidth;
        double cropHeight;
        if (imageAspect > targetAspect) {
            cropWidth = height * targetAspect;
            cropHeight = height;
            cropX = (width - cropWidth) / 2.0;
            cropY = 0.0;
        } else {
            cropWidth = width;
            cropHeight = width / targetAspect;
            cropX = 0.0;
            cropY = (height - cropHeight) / 2.0;
        }
        return normalizeRect(cropX, cropY, cropWidth, cropHeight, width, height);
    }

    public static String fullImageRect() {
        return normalizedRect(0.0, 0.0, 1.0, 1.0);
    }

    private static String normalizeRect(
            double x, double y, double width, double height, int imageWidth, int imageHeight) {
        return normalizedRect(
                x / imageWidth,
                y / imageHeight,
                width / imageWidth,
                height / imageHeight);
    }

    private static String normalizedRect(double x, double y, double width, double height) {
        return String.format(Locale.ROOT, "%.4f,%.4f,%.4f,%.4f", x, y, width, height);
    }
}
