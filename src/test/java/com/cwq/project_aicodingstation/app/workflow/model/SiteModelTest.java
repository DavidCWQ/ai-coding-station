package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.app.config.AppAssetConfig;
import com.cwq.project_aicodingstation.app.dto.AppReplaceImageRequest;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.InvalidCode;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.Plan;
import com.cwq.project_aicodingstation.core.parser.CodeParserExecutor;
import com.cwq.project_aicodingstation.core.parser.HtmlCodeParser;
import com.cwq.project_aicodingstation.core.parser.MultiFileCodeParser;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.UserMessage;
import com.cwq.project_aicodingstation.ai.utils.DeepSeekThinking;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class SiteModelTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
    private static final Plan BUILD = new Plan("GENERATE", false, "", List.of("首屏|咖啡|横版"), List.of());
    private static final Plan EDIT = new Plan("MODIFY", false, "", List.of(), List.of("样式"));
    private final ChatModel chat = mock(ChatModel.class);
    private final StreamingChatModel stream = mock(StreamingChatModel.class);
    private final PixabayImages pixabay = mock(PixabayImages.class);
    private final PexelsImages images = mock(PexelsImages.class);
    private final AppAssetConfig config = new AppAssetConfig();
    private final SiteModel model = new SiteModel(chat, stream,
            new CodeParserExecutor(List.of(new HtmlCodeParser(), new MultiFileCodeParser())),
            new SiteAssets(config, pixabay, images), new SiteSearch(false, "http://127.0.0.1:1", ""), true, 5000, 1024, 5);
    @TempDir Path src;
    @TempDir Path original;

    @ParameterizedTest
    @CsvSource({
            "做一家咖啡馆的官网,false,GENERATE,false",
            "把标题改短,true,MODIFY,false",
            "只把主色改成绿色，改完上线,true,MODIFY,true",
            "改完上线,true,MODIFY,true", "请问改完怎么上线？,true,CHAT,false",
            "改主色为绿色，暂时不要上线,true,MODIFY,false",
            "发布当前版,true,DEPLOY,true", "上线,false,CLARIFY,false", "发布V1,true,CLARIFY,false",
            "整站重做,true,CLARIFY,false", "怎么部署,true,CHAT,false", "暂时不要上线,true,CHAT,false",
            "改个标题,false,CLARIFY,false", "做个官网,true,CLARIFY,false",
            "做一家咖啡馆的官网，首屏放一张照片，菜单可以按咖啡和茶切换,false,GENERATE,false",
            "把标题颜色改掉，再做个首页,false,CLARIFY,false",
            "介绍复仇者联盟系列电影的ppt,false,GENERATE,false",
            "生成一个介绍复仇者联盟系列电影的ppt，网页形式就行,false,GENERATE,false",
            "6页的ppt,false,CLARIFY,false",
            "请搜索一下再生成ppt，最新系列的复联已经上映,true,MODIFY,false",
            "生成一个贪吃蛇小游戏,false,GENERATE,false",
            "写一份产品使用说明文档,false,GENERATE,false",
            "来一个番茄钟,false,GENERATE,false",
            "做一份个人简历页,false,GENERATE,false"
    })
    void deterministicIntent(String text, boolean hasBase, String action, boolean publish) {
        var plan = route(text, hasBase);
        assertEquals(action, plan.action());
        assertEquals(publish, plan.publishRequested());
        if ("CHAT".equals(action) || "CLARIFY".equals(action)) assertFalse(plan.clarification().isBlank());
        if ("MODIFY".equals(action)) assertTrue(plan.assetNeeds().isEmpty());
        verifyNoInteractions(chat, stream);
    }

    @Test
    void treatsSpacedPptAndPriorTopicAsAWebpageRequest() {
        assertEquals("介绍复仇者联盟系列电影的ppt", IntentRouter.normalize("介绍复仇者联盟系列电影的p p t"));
        assertEquals("介绍复仇者联盟系列电影的ppt", IntentRouter.normalize("介绍复仇者联盟系列电影的p\u2006p\u2006t"));
        assertEquals("GENERATE", route("介绍复仇者联盟系列电影的p p t", false).action());
        assertEquals("MODIFY", route("请搜索一下，在重建ppt，最新系列电影已经上映了。如果ppt有图会更好", true).action());
        assertEquals("GENERATE", model.route("直接生成", false,
                "用户：介绍复仇者联盟系列电影的ppt\n回复：请说明要介绍的主题，我按可翻页的网页来做。",
                new SiteTrace()).action());
        assertEquals("CLARIFY", model.route("直接生成", false, "用户：6页\n回复：请说明要介绍的主题。",
                new SiteTrace()).action());
        var genericChoice = model.route("做一套可翻页的幻灯片", false,
                "用户：6页的ppt\n回复：请说明要做什么，我按网页来做。\n选项：做一份产品说明页|做一套可翻页的幻灯片|做一个可以玩的小游戏",
                new SiteTrace());
        assertEquals("CLARIFY", genericChoice.action());
        assertTrue(genericChoice.clarification().contains("幻灯片"));
        verifyNoInteractions(chat, stream);
    }

    @Test
    void acceptsModelGenerateAsModifyWhenABaselineExists() {
        when(chat.chat(any(ChatRequest.class))).thenReturn(response("""
                {"action":"GENERATE","publishRequested":false,"clarification":"","assetNeeds":[],"changeScope":["内容"]}
                """));
        assertEquals("MODIFY", route("按刚才说的把角色介绍补全", true).action());
        var routed = org.mockito.ArgumentCaptor.forClass(ChatRequest.class);
        verify(chat).chat(routed.capture());
        assertTrue(routed.getValue().messages().getFirst().toString().contains("浏览器里打开"));
    }

    @Test
    void validatesStatelessStructuredResponsesAndNeverAcceptsModelInitiatedPublication() {
        when(chat.chat(any(ChatRequest.class))).thenReturn(
                response("不是 JSON"),
                response("""
                        {"action":"DEPLOY","publishRequested":true,"clarification":"","assetNeeds":[],"changeScope":[]}
                        """),
                response("""
                        {"action":"MODIFY","publishRequested":false,"clarification":"","assetNeeds":["横幅|自然|横版"],"changeScope":["首屏"]}
                        """),
                response("""
                        {"action":"CHAT","publishRequested":false,"clarification":"网格可以实现双栏布局。","assetNeeds":[],"changeScope":[]}
                        """));
        assertEquals("CLARIFY", route("随便", true).action());
        assertEquals("CLARIFY", route("随便", true).action());
        assertEquals(List.of("横幅|自然|横版"), route("首屏来一幅山景", true).assetNeeds());
        assertEquals("网格可以实现双栏布局。", route("网格有什么用？", false).clarification());
        var routed = org.mockito.ArgumentCaptor.forClass(ChatRequest.class);
        verify(chat, times(4)).chat(routed.capture());
        for (ChatRequest request : routed.getAllValues()) {
            assertEquals(1024, request.maxOutputTokens());
            assertEquals(Map.of("type", "disabled"), thinkingOf(request));
        }
        verifyNoInteractions(stream);
    }

    @Test
    void treatsImageReplacementQuestionsAsModifyAndKeepsSpeakerKeywords() {
        var plan = route("能找到对应音箱图片并代替展位图吗？", true);
        assertEquals("MODIFY", plan.action());
        assertEquals(List.of("配图|smart speaker|横版"), plan.assetNeeds());
        assertEquals("GENERATE", route("写一份智能音箱使用手册", false).action());
        assertEquals(List.of("首屏|smart speaker|横版"), route("写一份智能音箱使用手册", false).assetNeeds());
        verifyNoInteractions(chat, stream);
    }

    @Test
    void acceptsLooseRouterJsonAndClarifyOptions() {
        when(chat.chat(any(ChatRequest.class))).thenReturn(
                response("""
                        {"action":"MODIFY","publishRequested":false,"clarification":"","assetNeeds":[{"purpose":"配图","keywords":"smart speaker","aspect":"landscape"}],"changeScope":["图片"]}
                        """),
                response("""
                        {"action":"CLARIFY","publishRequested":false,"clarification":"要把当前占位图换成该音箱的实际或相近图片吗？","assetNeeds":[],"changeScope":[],"options":["请把当前占位图换成该音箱的实际或相近图片","先保持现在的占位图"]}
                        """));
        assertEquals(List.of("配图|smart speaker|横版"), route("页面上的图再看看", true).assetNeeds());
        var clarify = route("这个再考虑一下", true);
        assertEquals("CLARIFY", clarify.action());
        assertEquals("要把当前占位图换成该音箱的实际或相近图片吗？", clarify.clarification());
        assertEquals(List.of("请把当前占位图换成该音箱的实际或相近图片", "先保持现在的占位图"), clarify.options());
        assertEquals("MODIFY", model.route("请把当前占位图换成该音箱的实际或相近图片", true,
                "用户：能换图吗\n回复：要换吗\n选项：请把当前占位图换成该音箱的实际或相近图片|先保持现在的占位图",
                new SiteTrace()).action());
    }

    @Test
    void retainsOriginalAssetsAndDoesNotCollectForColorChange() throws IOException {
        Files.createDirectories(src.resolve("images"));
        Files.write(src.resolve("images/base.png"), PNG);
        upload();
        var manifest = JSON.readTree(collect(EDIT, original, src));
        assertEquals("images/base.png", manifest.get(0).path("path").asText());
        assertEquals(1, manifest.size());
        assertFalse(Files.exists(src.resolve("assets")));
        verifyNoInteractions(images);
    }

    @Test
    void uploadBeforeLibraryAndDeterministicReplacementDoNotMutateOldSource() throws IOException {
        upload();
        String html = "<html><body><img src='old.png'><picture><source srcset='old.png'><img src='old.png' srcset='old.png'></picture></body></html>";
        Files.writeString(original.resolve("index.html"), html);
        Files.writeString(src.resolve("index.html"), html);
        var manifest = JSON.readTree(collect(BUILD, original, src));
        assertEquals("img/20261224/photo.png", manifest.get(0).path("originalPath").asText());
        String web = manifest.get(0).path("path").asText();
        assertArrayEquals(PNG, Files.readAllBytes(src.resolve(web)));
        var request = new AppReplaceImageRequest();
        request.setNewImagePath("/img/20261224/photo.png");
        request.setTargetXpath("/picture[1]/img[1]");
        model.replace(original, src, request);
        var doc = Jsoup.parse(Files.readString(src.resolve("index.html")));
        assertEquals(web, doc.selectFirst("picture img").attr("src"));
        assertTrue(doc.select("source, [srcset]").isEmpty());
        assertEquals("old.png", doc.selectFirst("img").attr("src"));
        assertEquals(html, Files.readString(original.resolve("index.html")));
        assertEquals(1, JSON.readTree(collect(EDIT, original, src)).size());
        request.setNewImagePath("img/../index.html");
        assertThrows(IllegalArgumentException.class, () -> model.replace(original, src, request));
        verifyNoInteractions(images, chat, stream);
    }

    @Test
    void offlineFallbackAndLibraryPrivacyGates() throws IOException {
        when(images.fetch("coffee", "landscape")).thenReturn(Optional.empty());
        var manifest = JSON.readTree(collect(BUILD, original, src));
        assertEquals("CC0-1.0", manifest.get(0).path("license").asText());
        assertTrue(Files.readString(src.resolve(manifest.get(0).path("path").asText())).contains("<svg"));
        assertTrue(new PexelsImages(config, false, true, "test").fetch("coffee", "landscape").isEmpty());
        assertTrue(new PexelsImages(config, true, false, "test").fetch("coffee", "landscape").isEmpty());
        assertTrue(new PexelsImages(config, true, true, "test").fetch("private@email.invalid", "square").isEmpty());
    }

    @Test
    void libraryReceivesOnlyWhitelistedTopicAndOrientationAndHonorsQuota() throws IOException {
        Plan plan = new Plan("GENERATE", false, "", List.of("首屏|咖啡 private@example.com|竖版"), List.of());
        var photo = new StockImages.Photo(PNG, "离线样本", "https://www.pexels.com/photo/example-123/");
        when(images.fetch("coffee", "portrait")).thenReturn(Optional.of(photo));
        var manifest = JSON.readTree(collect(plan, original, src));
        verify(images).fetch("coffee", "portrait");
        assertEquals("离线样本", manifest.get(0).path("author").asText());
        assertEquals(photo.page(), manifest.get(0).path("originalPath").asText());
        config.setMaxImageCountPerApp(1);
        var next = new Plan("MODIFY", false, "", List.of("横版|自然"), List.of());
        assertThrows(com.cwq.project_aicodingstation.common.exception.BusinessException.class,
                () -> collect(next, original, src));
        assertFalse(Files.exists(src.resolve("assets/hills.svg")));
    }

    @Test
    void repairReceivesFailedCandidateAndOnlyReplacesDiagnosedFile() throws IOException {
        String page = "<html><body>品牌</body></html>";
        String first = "```html\n" + page + "\n```\n```css\nbody{color:red}\n```\n```js\nconst x = ;\n```";
        String fixed = "已修复\n```javascript\nconst x = 1;\n```";
        var inputs = responses(first, fixed);
        String assets = collect(BUILD, original, src);
        assertEquals(first, generate(BUILD, "multi_file", "做个官网", "祖先 V1", src, assets, "", t -> {}));
        StringBuilder delta = new StringBuilder();
        assertEquals(fixed, generate(BUILD, "multi_file", "做个官网", "祖先 V1", src, assets,
                "JS_SYNTAX script.js:1", delta::append));
        assertEquals(fixed, delta.toString());
        assertEquals(page, Files.readString(src.resolve("index.html")));
        assertEquals("body{color:red}", Files.readString(src.resolve("style.css")));
        assertEquals("const x = 1;", Files.readString(src.resolve("script.js")));
        var input = JSON.readTree(inputs.getLast());
        assertEquals("const x = ;", input.at("/sources/script.js").asText());
        assertEquals("JS_SYNTAX script.js:1", input.path("diagnostic").asText());
        assertEquals("祖先 V1", input.path("context").asText());
        assertEquals(JSON.readTree(assets), input.path("assets"));
    }

    @Test
    void rejectsPartialNewSiteDuplicateAndOffTargetChangesBeforeWriting() throws IOException {
        Files.writeString(src.resolve("index.html"), "old");
        Files.writeString(src.resolve("style.css"), "old");
        Files.writeString(src.resolve("script.js"), "old");
        responses("```html\nnew\n```", "```js\na\n```\n```javascript\nb\n```", "```css\nnew\n```", "```html\nnew");
        assertThrows(InvalidCode.class, () -> generate(BUILD, "multi_file", "", "", src, "[]", "", t -> {}));
        for (int i = 0; i < 3; i++) {
            assertThrows(InvalidCode.class, () -> generate(EDIT, "multi_file", "", "", src, "[]", "script.js:5", t -> {}));
        }
        for (String file : List.of("index.html", "style.css", "script.js")) assertEquals("old", Files.readString(src.resolve(file)));
    }

    @Test
    void singleFileIncludesSelectedSourceAndRejectsUnfitInputWithoutTruncation() throws IOException {
        Files.writeString(src.resolve("index.html"), "<html><body>V1</body></html>");
        var inputs = responses("<html><body>V4</body></html>");
        generate(EDIT, "html", "改标题", "选区 title", src, "[]", "", t -> {});
        assertTrue(inputs.getFirst().contains("V1"));
        assertEquals("<html><body>V4</body></html>", Files.readString(src.resolve("index.html")));
        Files.writeString(src.resolve("index.html"), "x".repeat(9000));
        assertThrows(IllegalArgumentException.class, () -> generate(EDIT, "html", "", "", src, "[]", "", t -> {}));
        assertEquals(1, inputs.size());
    }

    @Test
    void narrowsOverBudgetStyleEditsWithoutTruncatingOtherFiles() throws IOException {
        String big = "x".repeat(24000);
        Files.writeString(src.resolve("index.html"), big);
        Files.writeString(src.resolve("style.css"), "body{color:red}");
        Files.writeString(src.resolve("script.js"), "init()");
        var inputs = responses("```css\nbody{color:green}\n```");
        generate(EDIT, "multi_file", "改主色", "", src, "[]", "", t -> {});
        var input = JSON.readTree(inputs.getFirst());
        assertEquals("[\"style.css\"]", input.path("writable").toString());
        assertEquals("body{color:red}", input.at("/sources/style.css").asText());
        assertEquals(big, Files.readString(src.resolve("index.html")));
        assertEquals("body{color:green}", Files.readString(src.resolve("style.css")));
    }

    @Test
    void interruptionCancelsUpstreamAndIgnoresLateCallbacks() throws InterruptedException {
        var ready = new CountDownLatch(1);
        var handle = mock(StreamingHandle.class);
        var callback = new AtomicReference<StreamingChatResponseHandler>();
        var failure = new AtomicReference<Throwable>();
        var deltas = new ArrayList<String>();
        doAnswer(invocation -> {
            callback.set(invocation.getArgument(1));
            callback.get().onPartialResponse(new PartialResponse("start"), new PartialResponseContext(handle));
            ready.countDown();
            return null;
        }).when(stream).chat(any(ChatRequest.class), any(StreamingChatResponseHandler.class));
        Thread thread = Thread.startVirtualThread(() -> {
            try {
                generate(BUILD, "html", "", "", src, "[]", "", deltas::add);
            } catch (Exception e) {
                failure.set(e);
            }
        });
        assertTrue(ready.await(3, TimeUnit.SECONDS));
        thread.interrupt();
        thread.join(3000);
        assertInstanceOf(CancellationException.class, failure.get());
        verify(handle).cancel();
        callback.get().onPartialResponse("late");
        callback.get().onCompleteResponse(response("<html>late</html>"));
        assertEquals(List.of("start"), deltas);
        assertFalse(Files.exists(src.resolve("index.html")));
    }

    @Test
    void generationKeepsOutputBudgetAndDisablesThinkingUnlessRequested() {
        var requests = new ArrayList<ChatRequest>();
        String body = "```html\n<html><body>hi</body></html>\n```";
        doAnswer(invocation -> {
            requests.add(invocation.getArgument(0));
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            handler.onPartialResponse(body);
            handler.onCompleteResponse(response(body));
            return null;
        }).when(stream).chat(any(ChatRequest.class), any(StreamingChatResponseHandler.class));
        generate(BUILD, "html", "", "", src, "[]", "", t -> {});
        generate(BUILD, "html", "", "", src, "[]", "", t -> {}, t -> {}, true);
        assertEquals(1024, requests.get(0).maxOutputTokens());
        assertEquals(Map.of("type", "disabled"), thinkingOf(requests.get(0)));
        assertEquals(Map.of("type", "enabled"), thinkingOf(requests.get(1)));
        ChatRequest kept = DeepSeekThinking.apply(ChatRequest.builder().messages(UserMessage.from("hi")).maxOutputTokens(65536).build(), false);
        assertEquals(65536, kept.maxOutputTokens());
    }

    @Test
    void forwardsThinkingSeparatelyFromCode() {
        var handle = mock(StreamingHandle.class);
        var thoughts = new ArrayList<String>();
        var deltas = new ArrayList<String>();
        String body = "```html\n<html><body>hi</body></html>\n```";
        doAnswer(invocation -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            handler.onPartialThinking(new dev.langchain4j.model.chat.response.PartialThinking("先布局"),
                    new dev.langchain4j.model.chat.response.PartialThinkingContext(handle));
            handler.onPartialResponse(body);
            handler.onCompleteResponse(response(body));
            return null;
        }).when(stream).chat(any(ChatRequest.class), any(StreamingChatResponseHandler.class));
        assertEquals(body, generate(BUILD, "html", "", "", src, "[]", "", deltas::add, thoughts::add, false));
        assertEquals(List.of("先布局"), thoughts);
        assertEquals(List.of(body), deltas);
    }

    private Plan route(String message, boolean hasBase) {
        return model.route(message, hasBase, "", new SiteTrace());
    }

    private String collect(Plan plan, Path uploads, Path target) {
        return model.collect(plan, null, uploads, target);
    }

    private String generate(Plan plan, String type, String message, String context, Path target, String assets,
                            String diagnostic, Consumer<String> delta) {
        return generate(plan, type, message, context, target, assets, diagnostic, delta, thought -> {}, false);
    }

    private String generate(Plan plan, String type, String message, String context, Path target, String assets,
                            String diagnostic, Consumer<String> delta, Consumer<String> thoughts, boolean thinking) {
        var job = new SiteModel.Job(plan, null, type, message, context, null, target, assets, diagnostic, thinking);
        return model.generate(job, new SiteModel.Output() {
            public void delta(String agent, String text) { delta.accept(text); }
            public void thought(String agent, String text) { thoughts.accept(text); }
        }, new SiteTrace());
    }

    private void upload() throws IOException {
        Files.createDirectories(original.resolve("img/20261224"));
        Files.write(original.resolve("img/20261224/photo.png"), PNG);
    }

    private static ChatResponse response(String text) {
        return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
    }

    private static Object thinkingOf(ChatRequest request) {
        var parameters = (OpenAiChatRequestParameters) request.parameters();
        return parameters.customParameters().get("thinking");
    }

    private List<String> responses(String... bodies) {
        var pending = new ArrayDeque<>(List.of(bodies));
        var inputs = new ArrayList<String>();
        doAnswer(invocation -> {
            ChatRequest request = invocation.getArgument(0);
            inputs.add(((UserMessage) request.messages().getLast()).singleText());
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            String text = pending.remove();
            handler.onPartialResponse(text.substring(0, 4));
            handler.onPartialResponse(text.substring(4));
            handler.onCompleteResponse(response(text));
            return null;
        }).when(stream).chat(any(ChatRequest.class), any(StreamingChatResponseHandler.class));
        return inputs;
    }
}
