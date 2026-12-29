package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.InvalidCode;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** 主 agent 给各子 agent 的共同约定。结构不合格就整体作废；图片和搜索词是可选项，不合格的单条丢弃。 */
public record SiteBrief(String summary, String style, List<Section> sections, List<String> palette,
                        List<Interaction> interactions, List<Image> images, List<String> queries) {
    public record Section(String id, String name, String content) {}
    public record Interaction(String id, String behavior) {}
    public record Image(String purpose, String keywords, String aspect) {}

    static final Pattern KEYWORDS = Pattern.compile("[a-z]{2,20}(?: [a-z]{2,20}){0,2}");
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,40}");
    private static final Pattern COLOR = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Set<String> ASPECTS = Set.of("landscape", "portrait", "square");

    @JsonIgnore
    List<String> ids() {
        return Stream.concat(sections.stream().map(Section::id), interactions.stream().map(Interaction::id)).distinct().toList();
    }

    static SiteBrief parse(JsonNode node, boolean allowImages) {
        var sections = list(node.path("sections"), 1, 10, item -> new Section(
                text(item, "id", ID), text(item, "name", 40), text(item, "content", 600)));
        var interactions = list(node.path("interactions"), 0, 8, item -> new Interaction(
                text(item, "id", ID), text(item, "behavior", 300)));
        if (new HashSet<>(sections.stream().map(Section::id).toList()).size() != sections.size()) {
            throw new InvalidCode("页面方案中的区块 ID 重复");
        }
        var palette = list(node.path("palette"), 2, 6, item -> {
            if (!item.isTextual() || !COLOR.matcher(item.textValue()).matches()) throw new InvalidCode("页面方案中的颜色无效");
            return item.textValue();
        });
        var images = new ArrayList<Image>();
        for (JsonNode item : node.path("images")) {
            var image = new Image(item.path("purpose").asText("").strip(), item.path("keywords").asText("").strip()
                    .toLowerCase(java.util.Locale.ROOT), item.path("aspect").asText(""));
            if (allowImages && images.size() < 4 && !image.purpose().isEmpty() && image.purpose().length() <= 40
                    && KEYWORDS.matcher(image.keywords()).matches() && ASPECTS.contains(image.aspect())) images.add(image);
        }
        return new SiteBrief(text(node, "summary", 300), text(node, "style", 600), sections, palette, interactions,
                List.copyOf(images), queries(node.path("queries")));
    }

    static List<String> queries(JsonNode node) {
        var queries = new ArrayList<String>();
        for (JsonNode item : node) {
            String query = item.asText("").strip();
            if (queries.size() < 2 && !query.isEmpty() && query.length() <= 100 && !queries.contains(query)) queries.add(query);
        }
        return List.copyOf(queries);
    }

    private static <T> List<T> list(JsonNode node, int min, int max, Function<JsonNode, T> read) {
        if (!node.isArray() || node.size() < min || node.size() > max) throw new InvalidCode("页面方案的条目数量不符合要求");
        var values = new ArrayList<T>();
        node.forEach(item -> values.add(read.apply(item)));
        return List.copyOf(values);
    }

    private static String text(JsonNode node, String field, int max) {
        String value = node.path(field).asText("").strip();
        if (!node.path(field).isTextual() || value.isEmpty() || value.length() > max) {
            throw new InvalidCode("页面方案缺少有效的 " + field);
        }
        return value;
    }

    private static String text(JsonNode node, String field, Pattern pattern) {
        String value = text(node, field, 60);
        if (!pattern.matcher(value).matches()) throw new InvalidCode("页面方案中的 ID 无效");
        return value;
    }
}
