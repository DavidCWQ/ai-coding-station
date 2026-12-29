package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.app.config.AppAssetConfig;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PixabayImagesTest {
    private static final String TALL = "https://pixabay.com/photos/tall-1/";
    private static final String FIRST = "https://pixabay.com/photos/coffee-2/";
    private static final String SECOND = "https://pixabay.com/photos/coffee-3/";
    private static final String RESPONSE = """
            {"hits":[
             {"user":"A","pageURL":"%s","largeImageURL":"https://pixabay.com/get/a_1280.jpg","imageWidth":10,"imageHeight":20},
             {"user":"B","pageURL":"%s","largeImageURL":"https://pixabay.com/get/b_1280.jpg","imageWidth":20,"imageHeight":10},
             {"user":"C","pageURL":"%s","largeImageURL":"https://cdn.pixabay.com/photo/c_1280.jpg","imageWidth":20,"imageHeight":10}]}
            """.formatted(TALL, FIRST, SECOND);

    private final Map<String, String> cache = new HashMap<>();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private final List<URI> searches = new ArrayList<>();
    private final List<URI> loads = new ArrayList<>();
    private int busy;

    private PixabayImages library(String key) {
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(any())).thenAnswer(call -> cache.get(call.<String>getArgument(0)));
        doAnswer(call -> cache.put(call.getArgument(0), call.getArgument(1)))
                .when(values).set(anyString(), anyString(), any(Duration.class));
        return new PixabayImages(new AppAssetConfig(), redis, key) {
            @Override byte[] search(URI uri) {
                searches.add(uri);
                return RESPONSE.getBytes(StandardCharsets.UTF_8);
            }

            @Override byte[] load(URI uri) throws IOException {
                loads.add(uri);
                if (loads.size() <= busy) throw new IOException("图库返回 HTTP 429");
                return new byte[]{1};
            }

            @Override void pause() {}
        };
    }

    @Test
    void rotatesCandidatesWhenDownloadsAreThrottledAndGivesUpInTheEnd() {
        busy = 2;
        assertThat(library("secret").fetch("coffee", "landscape", Set.of()).orElseThrow().page()).isEqualTo(FIRST);
        assertThat(loads).extracting(URI::getPath).containsExactly("/get/b_1280.jpg", "/photo/c_1280.jpg", "/get/b_1280.jpg");
        assertThat(searches).hasSize(1);

        loads.clear();
        busy = Integer.MAX_VALUE;
        assertThat(library("secret").fetch("coffee", "landscape", Set.of())).isEmpty();
        assertThat(loads).hasSize(PixabayImages.MAX_DOWNLOADS);
    }

    @Test
    void cachesSearchesForADayAndSkipsUsedOrMisorientedPhotos() {
        var library = library("secret");
        var photo = library.fetch("coffee shop", "landscape", Set.of()).orElseThrow();
        assertThat(photo.page()).isEqualTo(FIRST);
        assertThat(photo.author()).isEqualTo("B");
        assertThat(library.fetch("coffee shop", "landscape", Set.of(FIRST)).orElseThrow().page()).isEqualTo(SECOND);
        assertThat(searches).singleElement().satisfies(uri -> assertThat(uri.toString())
                .contains("q=coffee+shop", "orientation=horizontal", "safesearch=true", "image_type=photo"));
        verify(values).set(anyString(), anyString(), eq(Duration.ofHours(24)));
        assertThat(cache.toString()).doesNotContain("secret");
        assertThat(library.fetch("coffee shop", "portrait", Set.of()).orElseThrow().page()).isEqualTo(TALL);
    }

    @Test
    void staysOffWithoutKeyOrCacheAndRejectsUnsafeInput() {
        assertThat(library("").fetch("coffee", "landscape", Set.of())).isEmpty();
        var library = library("secret");
        for (String text : List.of("咖啡", "a@b.com", "one two three four", "coffee&key=1", "13800000000")) {
            assertThat(library.fetch(text, "landscape", Set.of())).isEmpty();
        }
        assertThat(searches).isEmpty();
        when(values.get(any())).thenThrow(new RedisConnectionFailureException("offline"));
        assertThat(library.fetch("coffee", "landscape", Set.of())).isEmpty();
        assertThat(searches).isEmpty();
        assertThat(loads).isEmpty();
    }

    @Test
    void onlyAcceptsPixabayAddressesAndRealJpegs() throws IOException {
        assertThat(PixabayImages.valid("A", FIRST, "https://pixabay.com/get/a_1280.jpg")).isTrue();
        assertThat(PixabayImages.valid("A", FIRST, "https://pixabay.com.evil.example/a.jpg")).isFalse();
        assertThat(PixabayImages.valid("A", FIRST, "http://pixabay.com/get/a.jpg")).isFalse();
        assertThat(PixabayImages.valid("A", "https://evil.example/", "https://pixabay.com/get/a.jpg")).isFalse();
        assertThatThrownBy(() -> StockImages.validateJpeg("<html>".getBytes(StandardCharsets.UTF_8))).isInstanceOf(IOException.class);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "jpg", bytes);
        StockImages.validateJpeg(bytes.toByteArray());
    }
}
