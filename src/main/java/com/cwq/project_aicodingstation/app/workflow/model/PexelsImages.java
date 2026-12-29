package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.app.config.AppAssetConfig;
import com.cwq.project_aicodingstation.app.workflow.model.StockImages.Photo;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;

/** 默认离线。启用前需确认检索隐私、署名、本地存储、发布和源码再分发均获授权。 */
@Component
final class PexelsImages {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> KEYWORDS = Set.of("coffee", "nature", "food", "technology", "travel", "architecture");
    private static final Set<String> ASPECTS = Set.of("landscape", "portrait", "square");
    private final Semaphore slots = new Semaphore(2);
    private final AppAssetConfig config;
    private final String key;

    PexelsImages(AppAssetConfig config, @Value("${SITE_PEXELS_ENABLED:false}") boolean enabled,
                 @Value("${SITE_PEXELS_RIGHTS_VERIFIED:false}") boolean rightsVerified,
                 @Value("${SITE_PEXELS_API_KEY:}") String apiKey) {
        this.config = config;
        this.key = enabled && rightsVerified ? apiKey.strip() : "";
    }

    Optional<Photo> fetch(String topic, String aspect) {
        // 两个参数都必须是预定义常量，绝不把用户原文、模型关键词、地址或文件传出。
        if (key.isEmpty() || !KEYWORDS.contains(topic) || !ASPECTS.contains(aspect) || !slots.tryAcquire()) {
            return Optional.empty();
        }
        try {
            URI search = URI.create("https://api.pexels.com/v1/search?per_page=1&query=" + topic + "&orientation=" + aspect);
            JsonNode photo = JSON.readTree(StockImages.download(search, "application/json", 128 * 1024,
                    Map.of("Authorization", key))).path("photos").path(0);
            String author = photo.path("photographer").asText("").strip();
            String page = photo.path("url").asText("");
            String image = photo.path("src").path("large").asText("");
            if (author.isBlank() || author.length() > 100 || !page.matches("https://www\\.pexels\\.com/photo/[\\w-]+/?")
                    || !image.matches("https://images\\.pexels\\.com/photos/[0-9]+/[\\w-]+\\.jpe?g(?:\\?[\\w=.&%-]+)?")) {
                return Optional.empty();
            }
            SiteModel.checkCancelled();
            return Optional.of(new Photo(StockImages.jpeg(URI.create(image), config), author, page));
        } catch (IOException | IllegalArgumentException | BusinessException unavailable) {
            return Optional.empty();
        } finally {
            slots.release();
        }
    }
}
