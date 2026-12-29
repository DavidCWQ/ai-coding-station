package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.app.config.AppAssetConfig;
import com.cwq.project_aicodingstation.app.workflow.model.StockImages.Photo;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.locks.ReentrantLock;

/** 填了 Key 才启用。官方要求相同请求缓存 24 小时，缓存不可用时宁可不查。 */
@Component
@Slf4j
class PixabayImages {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> ORIENTATIONS = Map.of("landscape", "horizontal", "portrait", "vertical", "square", "all");
    static final int MAX_DOWNLOADS = 8;
    private final ReentrantLock searching = new ReentrantLock();
    private final AppAssetConfig config;
    private final StringRedisTemplate redis;
    private final String key;

    PixabayImages(AppAssetConfig config, StringRedisTemplate redis, @Value("${SITE_PIXABAY_API_KEY:}") String apiKey) {
        this.config = config;
        this.redis = redis;
        this.key = apiKey.strip();
    }

    /** 关键词只能是 1 到 3 个英文单词，不接受用户原文。used 是本站已用的图片详情页。 */
    Optional<Photo> fetch(String keywords, String aspect, Set<String> used) {
        if (key.isEmpty() || !SiteBrief.KEYWORDS.matcher(keywords).matches() || !ORIENTATIONS.containsKey(aspect)) {
            return Optional.empty();
        }
        try {
            var candidates = new ArrayList<JsonNode>();
            for (JsonNode hit : hits(keywords, aspect)) {
                if (!used.contains(hit.path("pageURL").asText("")) && valid(hit.path("user").asText("").strip(),
                        hit.path("pageURL").asText(""), hit.path("largeImageURL").asText(""))) candidates.add(hit);
            }
            if (!candidates.isEmpty()) return Optional.of(download(candidates));
        } catch (IOException | IllegalArgumentException | BusinessException | DataAccessException unavailable) {
            // 这些异常信息都不含请求地址，不会带出 Key。
            log.warn("pixabay unavailable: {}", unavailable instanceof IOException ? unavailable.getMessage()
                    : unavailable.getClass().getSimpleName());
        }
        return Optional.empty();
    }

    /** 图片服务器会随机返回 429 且 Retry-After 为 0，在候选图之间轮换重试，次数和时间都有上限。 */
    private Photo download(List<JsonNode> candidates) throws IOException {
        long deadline = System.nanoTime() + Duration.ofSeconds(6).toNanos();
        for (int attempt = 1; ; attempt++) {
            SiteModel.checkCancelled();
            JsonNode hit = candidates.get((attempt - 1) % candidates.size());
            try {
                return new Photo(load(URI.create(hit.path("largeImageURL").asText())),
                        hit.path("user").asText().strip(), hit.path("pageURL").asText());
            } catch (IOException failed) {
                if (attempt == MAX_DOWNLOADS || System.nanoTime() > deadline) {
                    throw new IOException(failed.getMessage() + "，已尝试 " + attempt + " 次");
                }
            }
            pause();
        }
    }

    void pause() {
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("已取消图片下载");
        }
    }

    static boolean valid(String author, String page, String image) {
        return !author.isBlank() && author.length() <= 100
                && page.matches("https://pixabay\\.com/[\\w/%.-]{1,300}")
                && image.matches("https://(?:cdn\\.)?pixabay\\.com/[\\w/.-]{1,300}\\.jpe?g");
    }

    private JsonNode hits(String keywords, String aspect) throws IOException {
        String cacheKey = "site:pixabay:v1:" + aspect + ":" + keywords;
        try {
            searching.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("已取消图片搜索");
        }
        try {
            String cached = redis.opsForValue().get(cacheKey);
            if (cached != null) return JSON.readTree(cached);
            var kept = JSON.createArrayNode();
            for (JsonNode hit : JSON.readTree(search(URI.create("https://pixabay.com/api/?key=" + encode(key) + "&q=" + encode(keywords)
                    + "&image_type=photo&safesearch=true&per_page=10&orientation=" + ORIENTATIONS.get(aspect)))).path("hits")) {
                int width = hit.path("imageWidth").asInt(), height = hit.path("imageHeight").asInt();
                if ("landscape".equals(aspect) && width <= height || "portrait".equals(aspect) && height <= width) continue;
                var item = kept.addObject();
                for (String field : Set.of("user", "pageURL", "largeImageURL")) item.put(field, hit.path(field).asText(""));
            }
            // 空结果同样缓存。写入失败会抛出，本次不使用未缓存的结果。
            redis.opsForValue().set(cacheKey, kept.toString(), Duration.ofHours(24));
            return kept;
        } finally {
            searching.unlock();
        }
    }

    byte[] search(URI uri) throws IOException {
        return StockImages.download(uri, "application/json", 256 * 1024, Map.of());
    }

    byte[] load(URI uri) throws IOException {
        return StockImages.jpeg(uri, config);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
