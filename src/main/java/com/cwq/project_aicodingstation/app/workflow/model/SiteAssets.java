package com.cwq.project_aicodingstation.app.workflow.model;

import cn.hutool.crypto.digest.DigestUtil;
import com.cwq.project_aicodingstation.app.config.AppAssetConfig;
import com.cwq.project_aicodingstation.app.dto.AppReplaceImageRequest;
import com.cwq.project_aicodingstation.app.service.impl.AppAssetServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

@Component
final class SiteAssets {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String UPLOAD = AppAssetConfig.IMAGE_WEB_ROOT_NO_SLASH + "/";
    private static final String COPIED = "assets/uploads/";
    private static final Pattern IMAGE = Pattern.compile(
            "(?:img|imgs|images|assets)/(?:[\\p{L}\\p{N}_-][\\p{L}\\p{N}_.-]*/){0,4}[\\p{L}\\p{N}_-][\\p{L}\\p{N}_.-]*\\.(?i:png|jpe?g|gif|webp|svg)");
    private final AppAssetConfig config;
    private final PixabayImages pixabay;
    private final PexelsImages pexels;

    private record Asset(String purpose, String path, String originalPath, String source, String author, String license) {}
    /** keywords 供 Pixabay 使用，只能是英文关键词。 */
    private record Need(String purpose, String topic, String keywords, String aspect) {}

    SiteAssets(AppAssetConfig config, PixabayImages pixabay, PexelsImages pexels) {
        this.config = config;
        this.pixabay = pixabay;
        this.pexels = pexels;
    }

    static String topic(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("咖啡") || lower.contains("coffee")) return "coffee";
        if (lower.matches("(?s).*(自然|山|海边|风景|nature).*")) return "nature";
        if (lower.matches("(?s).*(美食|烘焙|餐厅|food).*")) return "food";
        if (lower.matches("(?s).*(科技|技术|编程|technology).*")) return "technology";
        if (lower.matches("(?s).*(旅游|旅行|travel).*")) return "travel";
        if (lower.matches("(?s).*(建筑|architecture).*")) return "architecture";
        return "abstract";
    }

    /** 图库检索词：先用预定义主题，再把常见中文题材收成 1 到 3 个英文词。 */
    static String keywords(String text) {
        String mapped = topic(text);
        if (!"abstract".equals(mapped)) return mapped;
        String lower = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (lower.matches("(?s).*(音箱|喇叭|speaker).*")) return "smart speaker";
        if (lower.matches("(?s).*(婚礼|wedding).*")) return "wedding";
        if (lower.matches("(?s).*(电影|影片|movie|复仇者|漫威).*")) return "movie";
        if (lower.matches("(?s).*(花店|花束|flower).*")) return "flower shop";
        if (lower.matches("(?s).*(书店|bookstore|图书).*")) return "bookstore";
        if (lower.matches("(?s).*(简历|resume|办公室|office).*")) return "office";
        if (lower.matches("(?s).*(手机|电脑|耳机|相机|产品|product).*")) return "product";
        return "abstract";
    }

    static String need(String purpose, String text, String aspect) {
        return purpose + "|" + keywords(text) + "|" + aspect;
    }

    static Need parseNeed(String need) {
        String text = need == null ? "" : need;
        String[] parts = text.split("\\|", 3);
        String purpose = parts.length == 3 ? parts[0] : text;
        String raw = parts.length == 3 ? parts[1].strip().toLowerCase(Locale.ROOT) : "";
        String aspectText = parts.length == 3 ? parts[2] : text;
        String aspect = aspectText.contains("竖") || aspectText.contains("portrait") ? "portrait"
                : aspectText.contains("方") || aspectText.contains("square") ? "square" : "landscape";
        String mapped = keywords(text);
        String search = SiteBrief.KEYWORDS.matcher(raw).matches() ? raw : mapped;
        return new Need(purpose, mapped, search, aspect);
    }

    /** Pexels 只接受预定义主题；具体物件先落到最接近的一类。 */
    static String libraryTopic(String text) {
        String mapped = topic(text);
        if (!"abstract".equals(mapped)) return mapped;
        return switch (keywords(text)) {
            case "smart speaker", "product", "movie", "office" -> "technology";
            case "wedding", "flower shop", "bookstore" -> "architecture";
            default -> "abstract";
        };
    }

    /** 主 agent 给出关键词时按关键词找图，否则只用预定义主题。 */
    String collect(List<String> needs, List<SiteBrief.Image> planned, Path uploadsRoot, Path src) {
        if (!planned.isEmpty()) {
            // 关键词对不上预定义主题时，沿用需求原文的主题选内置插画。
            String general = String.join(" ", needs);
            return collect(planned.stream().map(item -> {
                String raw = item.keywords() == null ? "" : item.keywords().strip().toLowerCase(Locale.ROOT);
                String topic = keywords(item.purpose() + ' ' + raw + ' ' + general);
                String search = SiteBrief.KEYWORDS.matcher(raw).matches() ? raw : topic;
                return new Need(item.purpose(), topic, search, item.aspect());
            }).toList(), uploadsRoot, src);
        }
        return collect(needs.stream().map(SiteAssets::parseNeed).toList(), uploadsRoot, src);
    }

    private String collect(List<Need> needs, Path uploadsRoot, Path src) {
        try {
            Inventory inventory = new Inventory(src);
            if (needs.isEmpty()) return JSON.writeValueAsString(inventory.assets);
            var uploads = uploads(uploadsRoot).iterator();
            var pages = new HashSet<String>();
            for (Need need : needs.stream().limit(4).toList()) {
                SiteModel.checkCancelled();
                boolean added = false;
                while (uploads.hasNext() && !added) {
                    Path file = uploads.next();
                    if (Files.size(file) > config.getPreferredImageSizeBytes()) continue;
                    String original = webPath(uploadsRoot, file);
                    Asset asset = upload(need.purpose(), original);
                    added = inventory.add(asset, Files.readAllBytes(file)).equals(asset.path());
                }
                if (added) continue;
                // abstract 是没有匹配到主题时的占位词，拿去搜图没有意义。
                var photo = "abstract".equals(need.keywords()) || !SiteBrief.KEYWORDS.matcher(need.keywords()).matches()
                        ? Optional.<StockImages.Photo>empty()
                        : pixabay.fetch(need.keywords(), need.aspect(), pages);
                photo.ifPresent(value -> pages.add(value.page()));
                if (photo.isPresent() && inventory.addPhoto(need.purpose(), "Pixabay", "Pixabay Content License", photo.get())) continue;
                photo = pexels.fetch(libraryTopic(need.topic() + " " + need.keywords()), need.aspect());
                if (photo.isPresent() && inventory.addPhoto(need.purpose(), "Pexels",
                        "Pexels License; credit photographer and Pexels", photo.get())) continue;
                String name = switch (need.topic()) {
                    case "coffee", "food" -> "coffee";
                    case "nature", "travel" -> "hills";
                    default -> "shapes";
                };
                String resource = "site-assets/" + name + ".svg";
                byte[] bytes = new ClassPathResource(resource).getContentAsByteArray();
                inventory.add(new Asset(need.purpose(), "assets/" + name + ".svg", resource, "builtin", "AI Coding Station",
                        "CC0-1.0"), bytes);
            }
            return JSON.writeValueAsString(inventory.assets);
        } catch (IOException e) {
            throw new UncheckedIOException("收集站点图片失败", e);
        }
    }

    /** 图库要求注明来源。提示词已要求模型署名，这里只在页面用了图库照片却没写来源时补一行。 */
    static void credit(Path src, String manifest) {
        try {
            Path index = CandidateFiles.resolve(src, "index.html");
            if (!Files.isRegularFile(index)) return;
            String html = Files.readString(index);
            Path css = CandidateFiles.resolve(src, "style.css");
            String used = html + (Files.isRegularFile(css) ? Files.readString(css) : "");
            String text = Jsoup.parse(html).text();
            var credits = new LinkedHashSet<String>();
            for (var asset : JSON.readTree(manifest)) {
                String source = asset.path("source").asText(), page = asset.path("originalPath").asText();
                if (!List.of("Pixabay", "Pexels").contains(source) || !page.startsWith("https://")
                        || text.contains(source) || !used.contains(asset.path("path").asText())) continue;
                credits.add("<a href=\"" + HtmlUtils.htmlEscape(page) + "\" target=\"_blank\" rel=\"noopener\">" + source + " · "
                        + HtmlUtils.htmlEscape(asset.path("author").asText()) + "</a>");
            }
            if (credits.isEmpty()) return;
            String line = "<p class=\"photo-credit\">图片来自 " + String.join("、", credits) + "</p>\n";
            int at = html.lastIndexOf("</footer>");
            if (at < 0) at = html.lastIndexOf("</body>");
            if (at < 0) at = html.length();
            CandidateFiles.write(src, "index.html", (html.substring(0, at) + line + html.substring(at)).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("补充图片署名失败", e);
        }
    }

    private List<Path> uploads(Path root) throws IOException {
        Path images = CandidateFiles.resolve(root, AppAssetConfig.IMAGE_WEB_ROOT_NO_SLASH);
        if (!Files.isDirectory(images)) return List.of();
        try (var files = Files.walk(images, 4)) {
            return files.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .filter(path -> IMAGE.matcher(webPath(root, path)).matches())
                    .limit(config.getMaxImageCountPerApp())
                    .sorted(Comparator.comparingLong((Path p) -> p.toFile().lastModified()).reversed()
                            .thenComparing(Path::toString)).toList();
        }
    }

    private static Asset upload(String purpose, String original) {
        return new Asset(purpose, COPIED + original.substring(UPLOAD.length()), original, "upload", "用户", "用户提供，按原授权使用");
    }

    private static String webPath(Path root, Path path) {
        return root.toAbsolutePath().normalize().relativize(path.toAbsolutePath().normalize()).toString().replace('\\', '/');
    }

    private final class Inventory {
        private final Path root;
        private final List<Asset> assets = new ArrayList<>();
        private final Map<String, String> hashes = new HashMap<>();
        private long bytes;

        Inventory(Path root) throws IOException {
            this.root = root;
            Files.createDirectories(root);
            try (var files = Files.walk(root, 6)) {
                for (Path path : files.filter(p -> IMAGE.matcher(webPath(root, p)).matches()).sorted().toList()) {
                    SiteModel.checkCancelled();
                    String name = webPath(root, path);
                    Path file = CandidateFiles.resolve(root, name);
                    if (!Files.isRegularFile(file)) continue;
                    long size = Files.size(file);
                    AppAssetServiceImpl.checkImageQuota(config, assets.size(), bytes, size);
                    bytes += size;
                    hashes.putIfAbsent(DigestUtil.sha256Hex(file.toFile()), name);
                    assets.add(name.startsWith(COPIED) ? upload("原站图片", UPLOAD + name.substring(COPIED.length()))
                            : new Asset("原站图片", name, name, "baseline", "", "沿用原版本授权"));
                }
            }
        }

        /** 同一张图已在站内时返回 false，由调用方换下一个来源。 */
        boolean addPhoto(String purpose, String source, String license, StockImages.Photo photo) {
            String path = "assets/" + source.toLowerCase(Locale.ROOT) + "-" + DigestUtil.sha256Hex(photo.bytes()) + ".jpg";
            if (hashes.containsValue(path)) return false;
            add(new Asset(purpose, path, photo.page(), source, photo.author(), license), photo.bytes());
            return true;
        }

        String add(Asset asset, byte[] content) {
            String digest = DigestUtil.sha256Hex(content);
            String duplicate = hashes.get(digest);
            if (duplicate != null) return duplicate;
            AppAssetServiceImpl.checkImageQuota(config, assets.size(), bytes, content.length);
            if (Files.exists(CandidateFiles.resolve(root, asset.path()))) {
                throw new IllegalArgumentException("图片路径与基线文件冲突");
            }
            CandidateFiles.write(root, asset.path(), content);
            bytes += content.length;
            hashes.put(digest, asset.path());
            assets.add(asset);
            return asset.path();
        }
    }

    void replace(Path uploadsRoot, Path src, AppReplaceImageRequest request) {
        String raw = request.getNewImagePath();
        String original = raw == null ? "" : raw.strip().replaceFirst("^/", "");
        if (!original.startsWith(UPLOAD) || !IMAGE.matcher(original).matches()) {
            throw new IllegalArgumentException("请指定已上传的应用图片");
        }
        Path file = CandidateFiles.resolve(uploadsRoot, original);
        Path index = CandidateFiles.resolve(src, "index.html");
        try {
            if (!Files.isRegularFile(file) || Files.size(file) > config.getPreferredImageSizeBytes()) {
                throw new IllegalArgumentException("上传图片不存在或已超限");
            }
            Document document = Jsoup.parse(Files.readString(index));
            document.outputSettings().prettyPrint(false);
            Element target = locate(document, request);
            var images = target.getElementsByTag("img");
            if (images.size() != 1) throw new IllegalArgumentException("请精确选择一张图片");
            String path = new Inventory(src).add(upload("手动换图", original), Files.readAllBytes(file));
            Element img = images.getFirst();
            img.attr("src", path).removeAttr("srcset").removeAttr("sizes");
            Element picture = img.closest("picture");
            if (picture != null) picture.select("source").remove();
            CandidateFiles.write(src, "index.html", document.outerHtml().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("替换候选图片失败", e);
        }
    }

    private static Element locate(Document document, AppReplaceImageRequest request) {
        String xpath = request.getTargetXpath();
        String id = request.getTargetId();
        if (id != null && !id.isBlank()) {
            Element element = document.getElementById(id);
            if (element != null) return element;
        } else if (xpath != null && !xpath.isBlank()) {
            // 编辑桥传递的是相对 body 的逐级索引，只接受简单位置路径，不执行用户表达式。
            if (xpath.matches("(?:/[a-zA-Z][\\w-]*(?:\\[[1-9]\\d{0,4}])?){1,32}")) {
                String absolute = xpath.startsWith("/html") ? xpath : xpath.startsWith("/body") ? "/html" + xpath : "/html/body" + xpath;
                var matches = document.selectXpath(absolute);
                if (matches.size() == 1) return matches.getFirst();
            }
        } else {
            var tags = request.getTargetTagPath();
            String tag = request.getTargetTag();
            if (tags != null && !tags.isEmpty() && tags.size() <= 64 && tags.stream().allMatch(t -> t.matches("[a-zA-Z][\\w-]*"))) {
                var matches = document.select(String.join(" > ", tags));
                if (matches.size() == 1) return matches.getFirst();
            } else if (tag != null && !tag.isBlank()) {
                var classes = request.getTargetClassList();
                var matches = document.getElementsByTag(tag).stream()
                        .filter(e -> classes == null || classes.stream().allMatch(e::hasClass)).toList();
                if (matches.size() == 1) return matches.getFirst();
            }
        }
        throw new IllegalArgumentException("目标图片已变化或不唯一，请重新选择");
    }
}
