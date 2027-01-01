package dev.schaefer.immich.sidecar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.schaefer.immich.sidecar.application.ImagePreparationException;
import dev.schaefer.immich.sidecar.application.ImagePreparer;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import java.awt.image.BufferedImage;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ImagePreparerTest {

    private final ImagePreparer preparer = new ImagePreparer();

    @Test
    void scalesLargeImageDownToMaxLongEdgeAsJpeg() {
        byte[] original = TestImages.png(2500, 1250);

        PreparedImage prepared = preparer.prepare(original);

        assertEquals("image/jpeg", prepared.contentType());
        assertEquals(2048, prepared.width());
        assertEquals(1024, prepared.height());
        byte[] bytes = prepared.bytes();
        assertTrue(bytes.length >= 2);
        assertEquals((byte) 0xFF, bytes[0]);
        assertEquals((byte) 0xD8, bytes[1]);
        BufferedImage decoded = TestImages.decode(bytes);
        assertNotNull(decoded);
        assertEquals(2048, decoded.getWidth());
        assertEquals(1024, decoded.getHeight());
    }

    @Test
    void doesNotUpscaleSmallImage() {
        byte[] original = TestImages.png(400, 300);

        PreparedImage prepared = preparer.prepare(original);

        assertEquals(400, prepared.width());
        assertEquals(300, prepared.height());
        BufferedImage decoded = TestImages.decode(prepared.bytes());
        assertEquals(400, decoded.getWidth());
        assertEquals(300, decoded.getHeight());
    }

    @Test
    void producesOpaqueSrgbJpegAndFlattensTransparencyOntoWhite() {
        BufferedImage transparent = new BufferedImage(32, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 32; x++) {
                transparent.setRGB(x, y, x < 16 ? 0x00FF0000 : 0x80FF0000);
            }
        }
        byte[] original = TestImages.encode(transparent, "png");

        PreparedImage prepared = preparer.prepare(original);

        assertEquals("image/jpeg", prepared.contentType());
        BufferedImage decoded = TestImages.decode(prepared.bytes());
        assertTrue(decoded.getColorModel().getColorSpace().isCS_sRGB());
        assertTrue(!decoded.getColorModel().hasAlpha());
        int transparentPixel = decoded.getRGB(8, 8);
        assertEquals(255, (transparentPixel >> 16) & 0xFF, 10);
        assertEquals(255, (transparentPixel >> 8) & 0xFF, 10);
        assertEquals(255, transparentPixel & 0xFF, 10);
        int halfRed = decoded.getRGB(24, 8);
        assertEquals(255, (halfRed >> 16) & 0xFF, 10);
        assertTrue(((halfRed >> 8) & 0xFF) > 100 && ((halfRed >> 8) & 0xFF) < 155);
        assertTrue((halfRed & 0xFF) > 100 && (halfRed & 0xFF) < 155);
    }

    @Test
    void fallsBackToLowerJpegQualityToMeetSizeLimit() {
        BufferedImage noisy = noise(512, 512, 42L);
        byte[] original = TestImages.encode(noisy, "png");
        int sizeAt90 = TestImages.jpeg(noisy, 0.90f).length;
        int sizeAt60 = TestImages.jpeg(noisy, 0.60f).length;
        assertTrue(sizeAt60 < sizeAt90);
        long limit = sizeAt90 - 1L;

        PreparedImage prepared = new ImagePreparer(2048, limit).prepare(original);

        assertTrue(prepared.size() <= limit, "prepared size " + prepared.size());
        assertTrue(prepared.size() < sizeAt90, "expected lower quality to reduce size");
        assertEquals(512, prepared.width());
        assertEquals(512, prepared.height());
        assertNotNull(TestImages.decode(prepared.bytes()));
    }

    @Test
    void failsClearlyWhenMinimumQualityStillExceedsSizeLimit() {
        BufferedImage noisy = noise(512, 512, 42L);
        byte[] original = TestImages.encode(noisy, "png");
        int sizeAt60 = TestImages.jpeg(noisy, 0.60f).length;
        long impossibleLimit = sizeAt60 / 2L;

        ImagePreparationException failure = assertThrows(
                ImagePreparationException.class,
                () -> new ImagePreparer(2048, impossibleLimit).prepare(original));

        assertTrue(failure.getMessage().contains("exceed"), failure.getMessage());
        assertTrue(failure.getMessage().contains(String.valueOf(impossibleLimit)), failure.getMessage());
        assertTrue(failure.getMessage().contains("quality"), failure.getMessage());
    }

    @Test
    void declaresAuraSizeAndResolutionConstraints() {
        assertEquals(2048, ImagePreparer.MAX_LONG_EDGE);
        assertEquals(9_500_000L, ImagePreparer.MAX_SIZE_BYTES);
        assertEquals(90, ImagePreparer.INITIAL_QUALITY);
        assertEquals(60, ImagePreparer.MIN_QUALITY);
    }

    @Test
    void rejectsMalformedImageWithClearError() {
        ImagePreparationException failure =
                assertThrows(ImagePreparationException.class, () -> preparer.prepare("not-an-image".getBytes()));

        assertTrue(failure.getMessage().contains("image"), failure.getMessage().toLowerCase());
    }

    private static BufferedImage noise(int width, int height, long seed) {
        Random random = new Random(seed);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, random.nextInt(0x1000000));
            }
        }
        return image;
    }

    @Test
    void bakesExifOrientationIntoPixelsForAllOrientations() {
        int[][] source = {{20, 80, 140}, {200, 120, 40}};
        BufferedImage sourceImage = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 3; x++) {
                int value = source[y][x];
                sourceImage.setRGB(x, y, (value << 16) | (value << 8) | value);
            }
        }
        byte[] baseJpeg = TestImages.jpeg(sourceImage, 1.0f);
        Map<Integer, int[][]> expected = Map.of(
                1, new int[][] {{20, 80, 140}, {200, 120, 40}},
                2, new int[][] {{140, 80, 20}, {40, 120, 200}},
                3, new int[][] {{40, 120, 200}, {140, 80, 20}},
                4, new int[][] {{200, 120, 40}, {20, 80, 140}},
                5, new int[][] {{20, 200}, {80, 120}, {140, 40}},
                6, new int[][] {{200, 20}, {120, 80}, {40, 140}},
                7, new int[][] {{40, 140}, {120, 80}, {200, 20}},
                8, new int[][] {{140, 40}, {80, 120}, {20, 200}});

        for (Map.Entry<Integer, int[][]> entry : expected.entrySet()) {
            int orientation = entry.getKey();
            byte[] original = TestImages.jpegWithExifOrientation(baseJpeg, orientation);

            PreparedImage prepared = preparer.prepare(original);

            int[][] want = entry.getValue();
            int expectedHeight = want.length;
            int expectedWidth = want[0].length;
            assertEquals(expectedWidth, prepared.width(), "orientation " + orientation);
            assertEquals(expectedHeight, prepared.height(), "orientation " + orientation);
            BufferedImage decoded = TestImages.decode(prepared.bytes());
            assertEquals(expectedWidth, decoded.getWidth(), "orientation " + orientation);
            assertEquals(expectedHeight, decoded.getHeight(), "orientation " + orientation);
            for (int y = 0; y < expectedHeight; y++) {
                for (int x = 0; x < expectedWidth; x++) {
                    int rgb = decoded.getRGB(x, y);
                    int gray = (((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF)) / 3;
                    assertEquals(
                            want[y][x],
                            gray,
                            20,
                            "orientation " + orientation + " pixel (" + x + "," + y + ")");
                }
            }
        }
    }
}
