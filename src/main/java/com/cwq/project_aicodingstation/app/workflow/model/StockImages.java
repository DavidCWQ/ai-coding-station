package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.app.config.AppAssetConfig;
import com.cwq.project_aicodingstation.app.service.impl.AppAssetServiceImpl;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.net.ssl.HttpsURLConnection;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.Map;

/** 外部图库共用的下载和图片校验。地址须由调用方先按各自域名白名单检查。 */
final class StockImages {
    record Photo(byte[] bytes, String author, String page) {}

    private StockImages() {}

    static byte[] jpeg(URI uri, AppAssetConfig config) throws IOException {
        byte[] bytes = download(uri, "image/jpeg", 5 * 1024 * 1024, Map.of());
        validateJpeg(bytes);
        return AppAssetServiceImpl.prepareImage(bytes, "jpg", config).bytes();
    }

    /** 异常信息不得带上 uri，查询参数里可能有密钥。 */
    static byte[] download(URI uri, String mime, int limit, Map<String, String> headers) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(2000);
        connection.setReadTimeout(3000);
        connection.setRequestProperty("Accept", mime);
        connection.setRequestProperty("User-Agent", "AICodingStation/1.0");
        headers.forEach(connection::setRequestProperty);
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("图库返回 HTTP " + status);
            if (connection.getContentLengthLong() > limit || connection.getContentType() == null
                    || !mime.equals(connection.getContentType().split(";", 2)[0].strip().toLowerCase(Locale.ROOT))) {
                throw new IOException("图库返回不符合要求");
            }
            try (var in = connection.getInputStream()) {
                byte[] bytes = in.readNBytes(limit + 1);
                if (bytes.length > limit) throw new IOException("图库响应过大");
                return bytes;
            }
        } finally {
            connection.disconnect();
        }
    }

    static void validateJpeg(byte[] bytes) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var reader = ImageIO.getImageReadersByFormatName("JPEG").next();
            try {
                reader.setInput(input);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width > 4096 || height > 4096 || (long) width * height > 8_000_000) {
                    throw new IOException("图片解码尺寸过大");
                }
                reader.read(0);
            } finally {
                reader.dispose();
            }
        }
    }
}
