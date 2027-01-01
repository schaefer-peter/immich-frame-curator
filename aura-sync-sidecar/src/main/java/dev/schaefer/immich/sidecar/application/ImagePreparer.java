package dev.schaefer.immich.sidecar.application;

import com.drew.imaging.ImageMetadataReader;
import com.drew.imaging.ImageProcessingException;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import dev.schaefer.immich.sidecar.domain.PreparedImage;
import jakarta.enterprise.context.ApplicationScoped;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Objects;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

@ApplicationScoped
public class ImagePreparer {

    public static final int MAX_LONG_EDGE = 2048;
    /** Decimal 9.5 MB limit matching Aura's web uploader constraint. */
    public static final long MAX_SIZE_BYTES = 9_500_000L;
    public static final int INITIAL_QUALITY = 90;
    public static final int MIN_QUALITY = 60;
    public static final int QUALITY_STEP = 5;

    private final int maxLongEdge;
    private final long maxSizeBytes;

    public ImagePreparer() {
        this(MAX_LONG_EDGE, MAX_SIZE_BYTES);
    }

    public ImagePreparer(int maxLongEdge, long maxSizeBytes) {
        if (maxLongEdge <= 0) {
            throw new IllegalArgumentException("maxLongEdge must be positive");
        }
        if (maxSizeBytes <= 0) {
            throw new IllegalArgumentException("maxSizeBytes must be positive");
        }
        this.maxLongEdge = maxLongEdge;
        this.maxSizeBytes = maxSizeBytes;
    }

    public PreparedImage prepare(byte[] originalBytes) {
        Objects.requireNonNull(originalBytes, "originalBytes");
        if (originalBytes.length == 0) {
            throw new ImagePreparationException("Image file is empty");
        }
        BufferedImage source = decode(originalBytes);
        int orientation = readExifOrientation(originalBytes);
        int sourceWidth = source.getWidth();
        int sourceHeight = source.getHeight();
        boolean swapped = orientation >= 5;
        int orientedWidth = swapped ? sourceHeight : sourceWidth;
        int orientedHeight = swapped ? sourceWidth : sourceHeight;
        int targetWidth = orientedWidth;
        int targetHeight = orientedHeight;
        int longEdge = Math.max(orientedWidth, orientedHeight);
        if (longEdge > maxLongEdge) {
            if (orientedWidth >= orientedHeight) {
                targetWidth = maxLongEdge;
                targetHeight =
                        Math.max(1, (int) Math.round(orientedHeight * (maxLongEdge / (double) orientedWidth)));
            } else {
                targetHeight = maxLongEdge;
                targetWidth =
                        Math.max(1, (int) Math.round(orientedWidth * (maxLongEdge / (double) orientedHeight)));
            }
        }
        BufferedImage destination = new BufferedImage(targetWidth, targetHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = destination.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, targetWidth, targetHeight);
            graphics.setRenderingHint(
                    RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(
                    RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.scale(targetWidth / (double) orientedWidth, targetHeight / (double) orientedHeight);
            graphics.transform(orientationTransform(orientation, sourceWidth, sourceHeight));
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        byte[] jpeg = null;
        int lastSize = 0;
        for (int quality = INITIAL_QUALITY; quality >= MIN_QUALITY; quality -= QUALITY_STEP) {
            byte[] candidate = encodeJpeg(destination, quality);
            lastSize = candidate.length;
            if (lastSize <= maxSizeBytes) {
                jpeg = candidate;
                break;
            }
        }
        if (jpeg == null) {
            throw new ImagePreparationException(
                    "Prepared JPEG is "
                            + lastSize
                            + " bytes at minimum quality "
                            + MIN_QUALITY
                            + ", exceeding the limit of "
                            + maxSizeBytes
                            + " bytes");
        }
        return new PreparedImage(jpeg, "image/jpeg", targetWidth, targetHeight);
    }

    private static int readExifOrientation(byte[] bytes) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(bytes));
            for (Directory directory : metadata.getDirectories()) {
                if (directory instanceof ExifIFD0Directory exif) {
                    Integer orientation = exif.getInteger(ExifIFD0Directory.TAG_ORIENTATION);
                    if (orientation != null && orientation >= 1 && orientation <= 8) {
                        return orientation;
                    }
                }
            }
        } catch (ImageProcessingException | IOException ignored) {
            return 1;
        }
        return 1;
    }

    private static AffineTransform orientationTransform(int orientation, int sourceWidth, int sourceHeight) {
        int orientedWidth = orientation >= 5 ? sourceHeight : sourceWidth;
        int orientedHeight = orientation >= 5 ? sourceWidth : sourceHeight;
        return switch (orientation) {
            case 2 -> translateAndScale(orientedWidth, 0, -1, 1);
            case 3 -> translateAndRotate(orientedWidth, orientedHeight, Math.PI);
            case 4 -> translateAndScale(0, orientedHeight, 1, -1);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> translateAndRotate(orientedWidth, 0, Math.PI / 2);
            case 7 -> new AffineTransform(0, -1, -1, 0, orientedWidth, orientedHeight);
            case 8 -> translateAndRotate(0, orientedHeight, -Math.PI / 2);
            default -> new AffineTransform();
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

    private static BufferedImage decode(byte[] bytes) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                throw new ImagePreparationException("Could not create an image input stream");
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new ImagePreparationException("Unsupported or malformed image format");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                BufferedImage image = reader.read(0);
                if (image == null) {
                    throw new ImagePreparationException("Image decoder returned no pixels");
                }
                return image;
            } finally {
                reader.dispose();
            }
        } catch (ImagePreparationException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw new ImagePreparationException("Failed to decode image: " + failure.getMessage(), failure);
        }
    }

    private static byte[] encodeJpeg(BufferedImage image, int quality) {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ImageOutputStream imageOutput = ImageIO.createImageOutputStream(output)) {
            writer.setOutput(imageOutput);
            ImageWriteParam parameters = writer.getDefaultWriteParam();
            parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            parameters.setCompressionQuality(quality / 100.0f);
            writer.write(null, new IIOImage(image, null, null), parameters);
        } catch (IOException failure) {
            throw new ImagePreparationException("Failed to encode JPEG: " + failure.getMessage(), failure);
        } finally {
            writer.dispose();
        }
        return output.toByteArray();
    }
}
