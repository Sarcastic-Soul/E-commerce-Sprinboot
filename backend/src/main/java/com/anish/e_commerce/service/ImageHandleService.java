package com.anish.e_commerce.service;

import com.anish.e_commerce.exception.BusinessException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * Stores product images in S3 as JPEG in two widths, for cards and for the product
 * page. The saved URL names the large one; productImage() in the frontend picks.
 */
@Service
@Slf4j
public class ImageHandleService {

    static final int LARGE = 1200;
    static final int SMALL = 400;
    /** 40 megapixels: a small file can unpack into an image that fills the memory. */
    private static final long MAX_PIXELS = 40_000_000;

    private static final Pattern OWN_IMAGE =
        Pattern.compile("^/images/([0-9a-f-]{36})-" + LARGE + "\\.jpg$");

    private final ObjectProvider<S3Client> s3;
    private final String bucket;

    public ImageHandleService(
        ObjectProvider<S3Client> s3,
        @Value("${app.aws.image-bucket:}") String bucket
    ) {
        this.s3 = s3;
        this.bucket = bucket;
    }

    /** Returns the image's address on this site. */
    public String uploadFile(MultipartFile file) throws IOException {
        if (bucket.isBlank()) {
            throw new BusinessException("Image upload needs an S3 bucket (IMAGE_BUCKET)");
        }
        BufferedImage image = read(file.getBytes());
        String id = UUID.randomUUID().toString();
        for (int width : new int[] { SMALL, LARGE }) {
            byte[] jpeg = toJpeg(image, width);
            s3.getObject().putObject(
                r -> r
                    .bucket(bucket)
                    .key(key(id, width))
                    .contentType("image/jpeg")
                    // Every upload gets a new name, so browsers may keep it forever.
                    .cacheControl("public, max-age=31536000, immutable"),
                RequestBody.fromBytes(jpeg)
            );
        }
        return "/" + key(id, LARGE);
    }

    /** Ignores images that were not uploaded here, such as the seeded ones. */
    public boolean deleteImageByUrl(String imageUrl) {
        Matcher own = OWN_IMAGE.matcher(imageUrl);
        if (bucket.isBlank() || !own.matches()) return false;
        try {
            for (int width : new int[] { SMALL, LARGE }) {
                s3.getObject().deleteObject(r -> r.bucket(bucket).key(key(own.group(1), width)));
            }
            return true;
        } catch (RuntimeException e) {
            log.error("Failed to delete image {}", imageUrl, e);
            return false;
        }
    }

    private static String key(String id, int width) {
        return "images/" + id + "-" + width + ".jpg";
    }

    static BufferedImage read(byte[] bytes) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new BusinessException("Please upload a JPEG, PNG, GIF or WebP image");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) {
                    throw new BusinessException("This image is too large");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }

    /** Never scales up. Transparent parts become white, as JPEG has no transparency. */
    static byte[] toJpeg(BufferedImage image, int maxWidth) throws IOException {
        int width = Math.min(maxWidth, image.getWidth());
        int height = Math.max(1, Math.round((float) image.getHeight() * width / image.getWidth()));
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(image, 0, 0, width, height, Color.WHITE, null);
        g.dispose();

        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var stream = ImageIO.createImageOutputStream(out)) {
            ImageWriteParam settings = writer.getDefaultWriteParam();
            settings.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            settings.setCompressionQuality(0.82f);
            writer.setOutput(stream);
            writer.write(null, new IIOImage(scaled, null, null), settings);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }
}
