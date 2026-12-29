package com.cwq.project_aicodingstation.user.avatar;

import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;

/** 从用户给出的公开地址拉取头像。拒绝内网地址，避免被当成跳板。 */
@Component
public class HttpAvatarDownloader implements AvatarDownloader {

    private static final int MAX_REDIRECTS = 3;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    @Override
    public byte[] download(URI uri) {
        URI current = uri;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            assertPublicHttp(current);
            HttpResponse<InputStream> response = send(current);
            int status = response.statusCode();
            if (status >= 300 && status < 400) {
                String location = response.headers().firstValue("Location").orElse("");
                close(response.body());
                if (location.isBlank() || hop == MAX_REDIRECTS) {
                    throw failed("头像地址跳转无效");
                }
                current = current.resolve(location);
                continue;
            }
            if (status != 200) {
                close(response.body());
                throw failed("头像下载失败");
            }
            try (InputStream body = response.body()) {
                byte[] bytes = body.readNBytes(AvatarImage.MAX_BYTES + 1);
                if (bytes.length > AvatarImage.MAX_BYTES) {
                    throw failed("头像不能超过 2MB");
                }
                return bytes;
            } catch (IOException ex) {
                throw failed("头像下载失败");
            }
        }
        throw failed("头像下载失败");
    }

    static void assertPublicHttp(URI uri) {
        if (uri == null || uri.getHost() == null || uri.getHost().isBlank()) {
            throw failed("头像地址不合法");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw failed("头像地址只支持 http 或 https");
        }
        if (uri.getUserInfo() != null) {
            throw failed("头像地址不合法");
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.equals("metadata.google.internal")) {
            throw failed("头像地址不可用");
        }
        try {
            InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
            if (addresses.length == 0) {
                throw failed("头像地址不可用");
            }
            for (InetAddress address : addresses) {
                if (!isPublic(address)) {
                    throw failed("头像地址不可用");
                }
            }
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw failed("头像地址不可用");
        }
    }

    static boolean isPublic(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int first = bytes[0] & 0xFF;
            int second = bytes[1] & 0xFF;
            if (first == 100 && second >= 64 && second <= 127) {
                return false;
            }
            if (first == 169 && second == 254) {
                return false;
            }
            return first != 0;
        }
        if (bytes.length == 16) {
            int first = bytes[0] & 0xFF;
            return (first & 0xFE) != 0xFC;
        }
        return false;
    }

    private HttpResponse<InputStream> send(URI uri) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(8))
                .header("User-Agent", "AICodingStation/1.0")
                .header("Accept", "image/*,*/*;q=0.8")
                .GET()
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw failed("头像下载失败");
        } catch (IOException ex) {
            throw failed("头像下载失败");
        }
    }

    private static void close(InputStream body) {
        if (body == null) {
            return;
        }
        try {
            body.close();
        } catch (IOException ignored) {
            // 跳转响应体读不读都不影响下一跳
        }
    }

    private static BusinessException failed(String message) {
        return new BusinessException(ErrorCode.PARAMS_INVALID, message);
    }
}
