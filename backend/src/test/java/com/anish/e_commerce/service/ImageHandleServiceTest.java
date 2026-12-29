package com.anish.e_commerce.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.anish.e_commerce.exception.BusinessException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

class ImageHandleServiceTest {

    private final S3Client s3 = mock(S3Client.class);

    @SuppressWarnings("unchecked")
    private ImageHandleService service(String bucket) {
        ObjectProvider<S3Client> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(s3);
        return new ImageHandleService(provider, bucket);
    }

    private static byte[] png(int width, int height) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB), "png", out);
        return out.toByteArray();
    }

    private static BufferedImage decode(byte[] bytes) throws Exception {
        return ImageIO.read(new ByteArrayInputStream(bytes));
    }

    @Test
    void storesTwoSizesUnderANewName() throws Exception {
        String url = service("b").uploadFile(new MockMultipartFile("image", png(1600, 800)));

        assertThat(url).matches("/images/[0-9a-f-]{36}-1200\\.jpg");
        verify(s3, times(2)).putObject(any(Consumer.class), any(RequestBody.class));
        assertThat(service("b").deleteImageByUrl(url)).isTrue();
        verify(s3, times(2)).deleteObject(any(Consumer.class));
    }

    @Test
    void shrinksButNeverEnlargesAndTurnsTransparentWhite() throws Exception {
        BufferedImage small = decode(ImageHandleService.toJpeg(decode(png(1600, 800)), 400));
        assertThat(small.getWidth()).isEqualTo(400);
        assertThat(small.getHeight()).isEqualTo(200);
        assertThat(small.getRGB(10, 10)).isEqualTo(0xFFFFFFFF);
        assertThat(decode(ImageHandleService.toJpeg(decode(png(300, 100)), 400)).getWidth())
            .isEqualTo(300);
    }

    @Test
    void refusesFilesThatAreNotImages() {
        var file = new MockMultipartFile("image", "hello".getBytes());
        assertThatThrownBy(() -> service("b").uploadFile(file)).isInstanceOf(BusinessException.class);
        verify(s3, never()).putObject(any(Consumer.class), any(RequestBody.class));
    }

    @Test
    void leavesImagesFromElsewhereAlone() {
        assertThat(service("b").deleteImageByUrl("/seed/tshirt-1200.jpg")).isFalse();
        assertThat(service("b").deleteImageByUrl("https://example.com/a.jpg")).isFalse();
        verify(s3, never()).deleteObject(any(Consumer.class));
    }
}
