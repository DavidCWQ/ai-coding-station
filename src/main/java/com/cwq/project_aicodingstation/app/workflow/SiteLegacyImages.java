package com.cwq.project_aicodingstation.app.workflow;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 旧快照里的网络图片在导入时下载为本地文件，页面本身不再外链。 */
final class SiteLegacyImages {
    private static final int MAX_IMAGES = 32;
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final int MAX_REDIRECTS = 5;
    private static final byte[] PLACEHOLDER = java.util.HexFormat.of().parseHex(
            "89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c4890000000a49444154789c63000100000500010d0a2db40000000049454e44ae426082");
    private static final Pattern URL = Pattern.compile("https?://[^\\s\"'<>\\\\)]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE_ATTR = Pattern.compile(
            "(?i)(?:src|srcset|data-src|data-image|poster)\\s*=\\s*['\"]([^'\"]+)['\"]|url\\(\\s*['\"]?(https?://[^'\")\\s]+)['\"]?\\s*\\)");
    private static final Pattern DATA_ATTR = Pattern.compile(
            "(?i)(?:src|href)\\s*=\\s*['\"](data:image\\/[^'\"]+)['\"]");
    private static final Pattern EMPTY_SRC = Pattern.compile("(?i)(<img\\b[^>]*?\\ssrc\\s*=\\s*)(['\"])\\2");
    private static final Pattern IMAGE_EXT = Pattern.compile("(?i)\\.(?:png|jpe?g|gif|webp|svg)(?:[?#]|$)");
    private static final Pattern IMAGE_HOST = Pattern.compile(
            "(?i)(?:^|\\.)(?:picsum\\.photos|unsplash\\.com|pixabay\\.com|pexels\\.com|imgur\\.com|placeholder\\.com|placehold\\.co|dummyimage\\.com|loremflickr\\.com|fastly\\.picsum\\.photos)$");
    private static final List<String> TEXT_FILES = List.of("index.html", "style.css", "script.js");
    static final String ACCEPT = "image/jpeg,image/png,image/gif,image/webp,image/svg+xml,*/*;q=0.5";

    interface Fetch {
        Downloaded get(URI uri) throws IOException;
    }

    record Downloaded(byte[] bytes, String ext) {}

    private final Fetch fetch;

    SiteLegacyImages() {
        this(SiteLegacyImages::download);
    }

    SiteLegacyImages(Fetch fetch) {
        this.fetch = fetch;
    }

    void localize(Path source) throws IOException {
        Map<String, String> texts = new LinkedHashMap<>();
        for (String name : TEXT_FILES) {
            Path file = source.resolve(name);
            if (Files.isRegularFile(file)) texts.put(name, Files.readString(file, StandardCharsets.UTF_8));
        }
        if (texts.isEmpty()) return;
        Path images = Files.createDirectories(source.resolve("imgs"));
        int index = 1;
        Map<String, String> rewritten = new LinkedHashMap<>();
        for (String data : dataUrls(texts)) {
            Downloaded image = decodeData(data);
            String path = unused(images, index++, image.ext());
            Files.write(images.resolve(Path.of(path).getFileName()), image.bytes());
            rewritten.put(data, path);
        }
        List<String> remote = candidates(texts);
        if (remote.size() > MAX_IMAGES) throw new IOException("旧版图片数量超限");
        for (String url : remote) {
            Downloaded image;
            try {
                image = fetch.get(URI.create(url));
            } catch (IOException | RuntimeException ignored) {
                image = new Downloaded(PLACEHOLDER, "png");
            }
            String path = unused(images, index++, image.ext());
            Files.write(images.resolve(Path.of(path).getFileName()), image.bytes());
            rewritten.put(url, path);
        }
        boolean empty = texts.values().stream().anyMatch(text -> EMPTY_SRC.matcher(text).find());
        String placeholder = null;
        if (empty) {
            placeholder = unused(images, index, "png");
            Files.write(images.resolve(Path.of(placeholder).getFileName()), PLACEHOLDER);
        }
        for (var entry : texts.entrySet()) {
            String next = entry.getValue();
            for (var item : rewritten.entrySet()) next = next.replace(item.getKey(), item.getValue());
            if (placeholder != null) next = EMPTY_SRC.matcher(next).replaceAll("$1$2" + placeholder + "$2");
            if (!next.equals(entry.getValue())) {
                Files.writeString(source.resolve(entry.getKey()), next, StandardCharsets.UTF_8);
            }
        }
        if (rewritten.isEmpty() && placeholder == null) {
            try (var leftover = Files.list(images)) {
                if (leftover.findAny().isEmpty()) Files.deleteIfExists(images);
            }
        }
    }

    static List<String> dataUrls(Map<String, String> texts) {
        var found = new LinkedHashMap<String, Boolean>();
        for (String text : texts.values()) {
            Matcher attrs = DATA_ATTR.matcher(text);
            while (attrs.find()) found.put(attrs.group(1), true);
        }
        return new ArrayList<>(found.keySet());
    }

    static Downloaded decodeData(String url) {
        try {
            int comma = url.indexOf(',');
            if (comma < 0) return new Downloaded(PLACEHOLDER, "png");
            String meta = url.substring(5, comma);
            String payload = url.substring(comma + 1);
            byte[] bytes = meta.toLowerCase(Locale.ROOT).contains(";base64")
                    ? Base64.getDecoder().decode(payload)
                    : URLDecoder.decode(payload, StandardCharsets.UTF_8).getBytes(StandardCharsets.UTF_8);
            return new Downloaded(bytes, extension(bytes));
        } catch (RuntimeException | IOException e) {
            return new Downloaded(PLACEHOLDER, "png");
        }
    }

    static List<String> candidates(Map<String, String> texts) {
        var found = new LinkedHashMap<String, Boolean>();
        for (String text : texts.values()) {
            Matcher attrs = IMAGE_ATTR.matcher(text);
            while (attrs.find()) {
                String raw = attrs.group(1) != null ? attrs.group(1) : attrs.group(2);
                if (raw == null) continue;
                for (String part : raw.split(",")) {
                    String token = part.trim().split("\\s+")[0];
                    if (isRemote(token)) found.put(token, true);
                }
            }
            Matcher urls = URL.matcher(text);
            while (urls.find()) {
                String url = trimUrl(urls.group());
                if (isRemote(url) && imageLike(url)) found.putIfAbsent(url, true);
            }
        }
        return new ArrayList<>(found.keySet());
    }

    static boolean isRemote(String url) {
        return url != null && url.regionMatches(true, 0, "http", 0, 4) && url.contains("://");
    }

    static boolean imageLike(String url) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost() == null ? "" : uri.getHost();
            String path = uri.getPath() == null ? "" : uri.getPath();
            return IMAGE_EXT.matcher(path).find() || IMAGE_HOST.matcher(host).find();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    static String trimUrl(String url) {
        int end = url.length();
        while (end > 0 && ".,;".indexOf(url.charAt(end - 1)) >= 0) end--;
        return url.substring(0, end);
    }

    static String unused(Path images, int start, String ext) throws IOException {
        for (int i = start; i < start + 1000; i++) {
            String name = "legacy-" + i + "." + ext;
            if (!Files.exists(images.resolve(name))) return "imgs/" + name;
        }
        throw new IOException("无法分配本地图片名");
    }

    static Downloaded download(URI start) throws IOException {
        URI uri = start;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            requirePublic(uri);
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(3000);
            connection.setReadTimeout(8000);
            // Unsplash 等图床会按 Accept 返回 AVIF；当前只保存 JPEG/PNG/GIF/WebP/SVG。
            connection.setRequestProperty("Accept", ACCEPT);
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("User-Agent", "AICodingStation/1.0");
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.isBlank()) throw new IOException("图片跳转缺少地址");
                    uri = uri.resolve(location);
                    continue;
                }
                if (status != 200) throw new IOException("图片返回 HTTP " + status);
                if (connection.getContentLengthLong() > MAX_BYTES) throw new IOException("图片过大");
                try (var in = connection.getInputStream()) {
                    byte[] bytes = in.readNBytes(MAX_BYTES + 1);
                    if (bytes.length > MAX_BYTES) throw new IOException("图片过大");
                    return new Downloaded(bytes, extension(bytes));
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("图片跳转过多");
    }

    static void requirePublic(URI uri) throws IOException {
        if (uri == null || uri.getHost() == null || uri.getHost().isBlank()) throw new IOException("图片地址无效");
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) throw new IOException("图片地址无效");
        if (uri.getUserInfo() != null) throw new IOException("图片地址无效");
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.equals("localhost") || host.endsWith(".localhost") || host.endsWith(".local")
                || host.equals("metadata.google.internal")) {
            throw new IOException("图片地址不可用");
        }
        InetAddress[] addresses = InetAddress.getAllByName(host);
        if (addresses.length == 0) throw new IOException("图片地址不可用");
        for (InetAddress address : addresses) {
            if (blocked(address)) throw new IOException("图片地址不可用");
        }
    }

    static boolean blocked(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        byte[] bytes = address.getAddress();
        return bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc;
    }

    static String extension(byte[] bytes) throws IOException {
        if (bytes.length >= 3 && bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xd8 && bytes[2] == (byte) 0xff) return "jpg";
        if (bytes.length >= 8 && bytes[0] == (byte) 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47) return "png";
        if (bytes.length >= 6 && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F') return "gif";
        if (bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
                && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') return "webp";
        String head = new String(bytes, 0, Math.min(bytes.length, 256), StandardCharsets.UTF_8).stripLeading();
        if (head.startsWith("<svg") || head.startsWith("<?xml")) return "svg";
        throw new IOException("图片格式不受支持");
    }
}
