package dev.schaefer.immich.sidecar.adapters.upload.aura;

import java.util.Locale;

/**
 * Pixel rects in the spike-confirmed Aura wire format: four comma-separated integers
 * {@code "x,y,width,height"} in prepared-image pixels (for example {@code "0,0,1024,2048"} for a
 * full-image fit or {@code "200,0,1200,900"} for a centered 4:3 crop of a 1600x900 image). The
 * completed Aura Aspen spike (T7, D5/D6) confirmed integer pixel rects rather than normalized
 * decimals, with {@code rotation_cw=0} and all four {@code user_*_rect} fields set.
 */
public final class AuraCropGeometry {

    public static final double ASPEN_FRAME_ASPECT_RATIO = 4.0 / 3.0;

    private AuraCropGeometry() {
    }

    public static String centeredCropRect(int width, int height, double targetAspect) {
        if (width <= 0 || height <= 0 || !(targetAspect > 0.0) || Double.isInfinite(targetAspect)) {
            return fullImageRect(width, height);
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
        return pixelRect(cropX, cropY, cropWidth, cropHeight);
    }

    public static String fullImageRect(int width, int height) {
        return pixelRect(0.0, 0.0, Math.max(0, width), Math.max(0, height));
    }

    private static String pixelRect(double x, double y, double width, double height) {
        return String.format(
                Locale.ROOT,
                "%d,%d,%d,%d",
                Math.round(x),
                Math.round(y),
                Math.round(width),
                Math.round(height));
    }
}
