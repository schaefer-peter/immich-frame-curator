package dev.schaefer.immich.sidecar;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;

final class TestImages {

    private TestImages() {
    }

    static byte[] png(int width, int height) {
        BufferedImage image = gradient(width, height);
        return encode(image, "png");
    }

    static BufferedImage gradient(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int red = (x * 255) / Math.max(1, width - 1);
                    int green = (y * 255) / Math.max(1, height - 1);
                    int blue = ((x + y) * 255) / Math.max(1, width + height - 2);
                    graphics.setColor(new Color(red, green, blue));
                    graphics.fillRect(x, y, 1, 1);
                }
            }
        } finally {
            graphics.dispose();
        }
        return image;
    }

    static byte[] jpeg(BufferedImage image, float quality) {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            var writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            try (var imageOutput = ImageIO.createImageOutputStream(output)) {
                writer.setOutput(imageOutput);
                var parameters = writer.getDefaultWriteParam();
                parameters.setCompressionMode(javax.imageio.ImageWriteParam.MODE_EXPLICIT);
                parameters.setCompressionQuality(quality);
                writer.write(null, new javax.imageio.IIOImage(image, null, null), parameters);
            } finally {
                writer.dispose();
            }
            return output.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static byte[] encode(BufferedImage image, String format) {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, format, output)) {
                throw new IllegalStateException("No image writer for " + format);
            }
            return output.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static BufferedImage decode(byte[] bytes) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) {
                throw new IllegalArgumentException("Unsupported image bytes");
            }
            return image;
        } catch (IOException failure) {
            throw new IllegalArgumentException(failure);
        }
    }

    static byte[] jpegWithExifOrientation(byte[] jpeg, int orientation) {
        byte[] exif = exifApp1(orientation);
        byte[] result = new byte[jpeg.length + exif.length];
        System.arraycopy(jpeg, 0, result, 0, 2);
        System.arraycopy(exif, 0, result, 2, exif.length);
        System.arraycopy(jpeg, 2, result, 2 + exif.length, jpeg.length - 2);
        return result;
    }

    private static byte[] exifApp1(int orientation) {
        byte[] payload = new byte[32];
        payload[0] = 'E';
        payload[1] = 'x';
        payload[2] = 'i';
        payload[3] = 'f';
        payload[4] = 0;
        payload[5] = 0;
        // TIFF little-endian header: II, 42, IFD0 offset 8.
        payload[6] = 'I';
        payload[7] = 'I';
        payload[8] = 0x2A;
        payload[9] = 0x00;
        payload[10] = 0x08;
        payload[11] = 0x00;
        payload[12] = 0x00;
        payload[13] = 0x00;
        // IFD0 with one entry: orientation tag 0x0112, SHORT, count 1.
        payload[14] = 0x01;
        payload[15] = 0x00;
        payload[16] = 0x12;
        payload[17] = 0x01;
        payload[18] = 0x03;
        payload[19] = 0x00;
        payload[20] = 0x01;
        payload[21] = 0x00;
        payload[22] = 0x00;
        payload[23] = 0x00;
        payload[24] = (byte) orientation;
        payload[25] = 0x00;
        // Next IFD offset = 0 (bytes 26..29). Parity byte already zero.
        byte[] segment = new byte[4 + payload.length];
        segment[0] = (byte) 0xFF;
        segment[1] = (byte) 0xE1;
        int length = payload.length + 2;
        segment[2] = (byte) ((length >> 8) & 0xFF);
        segment[3] = (byte) (length & 0xFF);
        System.arraycopy(payload, 0, segment, 4, payload.length);
        return segment;
    }
}
