package com.cwq.project_aicodingstation.user.avatar;

import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BusinessException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Locale;

/** 只接受常见位图。按文件头识别，不信任外部声明的类型。 */
public final class AvatarImage {

    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_EDGE = 4096;

    private AvatarImage() {
    }

    record Detected(String extension, String contentType) {
    }

    static Detected detect(byte[] bytes) {
        if (bytes == null || bytes.length < 12) {
            throw invalid("头像不是有效图片");
        }
        if (bytes.length > MAX_BYTES) {
            throw invalid("头像不能超过 2MB");
        }
        if (isJpeg(bytes)) {
            assertDecodable(bytes, "JPEG");
            return new Detected("jpg", "image/jpeg");
        }
        if (isPng(bytes)) {
            assertDecodable(bytes, "PNG");
            return new Detected("png", "image/png");
        }
        if (isGif(bytes)) {
            return new Detected("gif", "image/gif");
        }
        if (isWebp(bytes)) {
            return new Detected("webp", "image/webp");
        }
        throw invalid("头像只支持 JPG、PNG、GIF 或 WebP");
    }

    public static String contentTypeFor(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) {
            return "image/jpeg";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".gif")) {
            return "image/gif";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        throw invalid("头像文件名不合法");
    }

    private static boolean isJpeg(byte[] bytes) {
        return bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xD8 && bytes[2] == (byte) 0xFF;
    }

    private static boolean isPng(byte[] bytes) {
        return bytes[0] == (byte) 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47
                && bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A;
    }

    private static boolean isGif(byte[] bytes) {
        return bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8'
                && (bytes[4] == '7' || bytes[4] == '9') && bytes[5] == 'a';
    }

    private static boolean isWebp(byte[] bytes) {
        return bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
    }

    private static void assertDecodable(byte[] bytes, String format) {
        Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format);
        if (!readers.hasNext()) {
            throw invalid("头像不是有效图片");
        }
        ImageReader reader = readers.next();
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(input);
            int width = reader.getWidth(0);
            int height = reader.getHeight(0);
            if (width <= 0 || height <= 0 || width > MAX_EDGE || height > MAX_EDGE) {
                throw invalid("头像尺寸不合法");
            }
        } catch (IOException ex) {
            throw invalid("头像不是有效图片");
        } finally {
            reader.dispose();
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.PARAMS_INVALID, message);
    }
}
