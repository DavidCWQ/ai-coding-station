package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.app.config.AppAssetConfig;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.InvalidCode;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.Plan;
import com.cwq.project_aicodingstation.core.parser.CodeParserExecutor;
import com.cwq.project_aicodingstation.core.parser.HtmlCodeParser;
import com.cwq.project_aicodingstation.core.parser.MultiFileCodeParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class SiteTeamTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Plan BUILD = new Plan("GENERATE", false, "", List.of("首屏|coffee|横版"), List.of());
    private static final String BRIEF = """
            {"summary":"山岚咖啡馆官网","style":"温暖","sections":[{"id":"hero","name":"首屏","content":"店名"}],
             "palette":["#ffffff","#111111"],"interactions":[{"id":"menu-toggle","behavior":"切换 is-open"}],
             "images":[{"purpose":"首屏主图","keywords":"coffee shop","aspect":"landscape"},
                       {"purpose":"泄露","keywords":"call 13800000000","aspect":"landscape"}],
             "queries":[]}""";
    private static final String HTML = """
            <html><head><link rel="stylesheet" href="style.css"></head><body><section id="hero">山岚</section>
            <button id="menu-toggle">菜单</button><script src="script.js"></script></body></html>""";
    private static final String CSS = "body{color:red}";
    private static final String JS = "const x = 1;";

    private final StreamingChatModel stream = mock(StreamingChatModel.class);
    private final PixabayImages pixabay = mock(PixabayImages.class);
    private final SiteModel model = model(true);
    private final Map<String, ArrayDeque<String>> answers = new ConcurrentHashMap<>();
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final Map<String, JsonNode> inputs = new ConcurrentHashMap<>();
    private final Map<String, StringBuffer> drafts = new ConcurrentHashMap<>();
    private final SiteTrace trace = new SiteTrace();
    private final SiteModel.Output output = new SiteModel.Output() {
        public void delta(String agent, String text) { drafts.computeIfAbsent(agent, key -> new StringBuffer()).append(text); }
        public void thought(String agent, String text) {}
    };
    @TempDir Path src;
    @TempDir Path uploads;

    private SiteModel model(boolean enabled) {
        var config = new AppAssetConfig();
        return new SiteModel(mock(ChatModel.class), stream,
                new CodeParserExecutor(List.of(new HtmlCodeParser(), new MultiFileCodeParser())),
                new SiteAssets(config, pixabay, mock(PexelsImages.class)),
                new SiteSearch(false, "http://127.0.0.1:1", ""), enabled, 50000, 1024, 5);
    }

    @BeforeEach
    void setup() {
        answer("lead", BRIEF);
        answer("html", fence("html", HTML));
        answer("css", fence("css", CSS));
        answer("js", fence("javascript", JS));
        doAnswer(call -> {
            ChatRequest request = call.getArgument(0);
            String agent = agent(request);
            calls.add(agent);
            inputs.put(agent, JSON.readTree(((UserMessage) request.messages().getLast()).singleText()));
            StreamingChatResponseHandler handler = call.getArgument(1);
            String text = answers.get(agent).remove();
            handler.onPartialResponse(text);
            handler.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(text)).tokenUsage(new TokenUsage(10, 5)).build());
            return null;
        }).when(stream).chat(any(ChatRequest.class), any(StreamingChatResponseHandler.class));
    }

    @Test
    void htmlRunsFirstThenStyleAndScriptReadItAndReplyKeepsFileOrder() throws IOException {
        SiteBrief brief = brief();
        String reply = generate(brief, "");
        assertThat(calls.subList(0, 2)).containsExactly("lead", "html");
        assertThat(calls.subList(2, 4)).containsExactlyInAnyOrder("css", "js");
        assertThat(inputs.get("css").at("/sources/index.html").asText()).contains("id=\"hero\"");
        assertThat(inputs.get("js").at("/sources/index.html").asText()).contains("id=\"hero\"");
        assertThat(read("index.html")).isEqualTo(HTML.strip());
        assertThat(read("style.css")).isEqualTo(CSS);
        assertThat(read("script.js")).isEqualTo(JS);
        assertThat(reply).startsWith("山岚咖啡馆官网").containsSubsequence("index.html", "```html", "style.css\n```css", "script.js\n```javascript");
        assertThat(drafts).containsOnlyKeys("html", "css", "js");
        assertThat(drafts.get("css").toString()).contains(CSS).doesNotContain(JS);
        var view = trace.snapshot();
        assertThat(view.path("mode").asText()).isEqualTo("team");
        assertThat(view.path("agents")).hasSize(4).allSatisfy(item -> {
            assertThat(item.path("status").asText()).isEqualTo("done");
            assertThat(item.path("outputTokens").asInt()).isEqualTo(5);
        });
        assertThat(view.toString()).doesNotContain("子 agent", "const x");
    }

    @Test
    void invalidPlanFallsBackAndOnlyMultiFileCreationUsesTheTeam() {
        answers.get("lead").clear();
        answer("lead", "{\"summary\":\"缺字段\"}");
        assertThat(model.brief(BUILD, "做官网", "", trace)).isNull();
        assertThat(trace.snapshot().path("mode").asText()).isEqualTo("single");
        assertThat(trace.snapshot().path("fallback").asText()).contains("单次生成");
        answer("lead", "不是 JSON");
        assertThat(model.brief(BUILD, "做官网", "", new SiteTrace())).isNull();
        assertThat(model.usesTeam(BUILD, "multi_file")).isTrue();
        assertThat(model.usesTeam(BUILD, "html")).isFalse();
        assertThat(model.usesTeam(new Plan("MODIFY", false, "", List.of(), List.of()), "multi_file")).isFalse();
        assertThat(model(false).usesTeam(BUILD, "multi_file")).isFalse();
    }

    @Test
    void onlySafeKeywordsReachTheImageLibraryAndNoneWhenImagesAreRefused() throws IOException {
        SiteBrief brief = brief();
        assertThat(brief.images()).extracting(SiteBrief.Image::keywords).containsExactly("coffee shop");
        var manifest = JSON.readTree(model.collect(BUILD, brief, uploads, src));
        verify(pixabay).fetch("coffee shop", "landscape", Collections.emptySet());
        assertThat(manifest.get(0).path("source").asText()).isEqualTo("builtin");
        answer("lead", BRIEF);
        var noImages = new Plan("GENERATE", false, "", List.of(), List.of());
        assertThat(model.brief(noImages, "无图官网", "", new SiteTrace()).images()).isEmpty();
    }

    @Test
    void buildFailureOnlyReplacesTheBlamedFile() throws IOException {
        SiteBrief brief = brief();
        generate(brief, "");
        calls.clear();
        answer("js", fence("js", "const x = 2;"));
        String diagnostic = "{\"stage\":\"build\",\"code\":\"JS_SYNTAX\",\"file\":\"script.js\",\"line\":1}";
        String reply = generate(brief, diagnostic);
        assertThat(calls).containsExactly("js");
        assertThat(inputs.get("js").path("diagnostic").asText()).isEqualTo(diagnostic);
        assertThat(inputs.get("js").at("/sources/script.js").asText()).isEqualTo(JS);
        assertThat(read("style.css")).isEqualTo(CSS);
        assertThat(reply).contains("const x = 2;", CSS, "id=\"hero\"");
    }

    @Test
    void failedStyleKeepsFinishedFilesAndIsRetriedAlone() throws IOException {
        SiteBrief brief = brief();
        answers.get("css").clear();
        answer("css", "```css\nbody{");
        assertThatThrownBy(() -> generate(brief, "")).isInstanceOf(InvalidCode.class).hasMessageStartingWith("style.css：");
        assertThat(read("script.js")).isEqualTo(JS);
        assertThat(SiteTeam.pending(src, "style.css：代码块未闭合")).containsExactly("css");
        calls.clear();
        answer("css", fence("css", CSS));
        generate(brief, "style.css：代码块未闭合");
        assertThat(calls).containsExactly("css");
    }

    @Test
    void missingAgreedIdsAreSentBackOnlyOnce() throws IOException {
        SiteBrief brief = brief();
        String broken = HTML.replace("menu-toggle", "other");
        answers.get("html").clear();
        answer("html", fence("html", broken));
        answer("html", fence("html", broken));
        assertThatThrownBy(() -> generate(brief, "")).isInstanceOf(InvalidCode.class).hasMessageContaining("menu-toggle");
        assertThat(calls).containsExactly("lead", "html");
        assertThat(src.resolve("index.html")).doesNotExist();
        generate(brief, "index.html：缺少约定的 ID menu-toggle");
        assertThat(read("script.js")).isEqualTo(JS);
    }

    @Test
    void addsMissingPhotoCreditOnlyForUsedLibraryPhotos() throws IOException {
        String assets = """
                [{"path":"assets/a.jpg","source":"Pixabay","author":"A<b>","originalPath":"https://pixabay.com/photos/a-1/"},
                 {"path":"assets/b.jpg","source":"Pixabay","author":"未使用","originalPath":"https://pixabay.com/photos/b-2/"},
                 {"path":"assets/c.svg","source":"builtin","author":"站点","originalPath":"site-assets/c.svg"}]""";
        Files.writeString(src.resolve("index.html"), "<html><body><footer>山岚</footer></body></html>");
        Files.writeString(src.resolve("style.css"), "body{background:url(assets/a.jpg)}");
        SiteAssets.credit(src, assets);
        String credited = read("index.html");
        assertThat(credited).contains("图片来自 <a href=\"https://pixabay.com/photos/a-1/\"", "Pixabay · A&lt;b&gt;</a></p>\n</footer>")
                .doesNotContain("未使用", "站点");
        SiteAssets.credit(src, assets);
        assertThat(read("index.html")).isEqualTo(credited);
    }

    @Test
    void anUnlocatedFailureUsesOneWholeRepair() throws IOException {
        SiteBrief brief = brief();
        generate(brief, "");
        calls.clear();
        answer("site", fence("js", "const x = 3;"));
        generate(brief, "{\"stage\":\"smoke\",\"code\":\"PAGE_ERROR\",\"file\":\"\",\"line\":0}");
        assertThat(calls).containsExactly("site");
        assertThat(read("script.js")).isEqualTo("const x = 3;");
        assertThat(read("style.css")).isEqualTo(CSS);
    }

    @Test
    void cancellationStopsBothParallelAgentsBeforeReturning() throws Exception {
        SiteBrief brief = brief();
        Files.writeString(src.resolve("index.html"), HTML);
        var ready = new CountDownLatch(2);
        var handles = new CopyOnWriteArrayList<StreamingHandle>();
        doAnswer(call -> {
            var handle = mock(StreamingHandle.class);
            handles.add(handle);
            call.<StreamingChatResponseHandler>getArgument(1)
                    .onPartialResponse(new PartialResponse("```"), new PartialResponseContext(handle));
            ready.countDown();
            return null;
        }).when(stream).chat(any(ChatRequest.class), any(StreamingChatResponseHandler.class));
        var failure = new AtomicReference<Throwable>();
        Thread worker = Thread.startVirtualThread(() -> {
            try {
                generate(brief, "");
            } catch (Exception e) {
                failure.set(e);
            }
        });
        assertThat(ready.await(3, TimeUnit.SECONDS)).isTrue();
        worker.interrupt();
        assertThat(worker.join(java.time.Duration.ofSeconds(3))).isTrue();
        assertThat(failure.get()).isInstanceOf(CancellationException.class);
        assertThat(handles).hasSize(2).allSatisfy(handle -> verify(handle).cancel());
        assertThat(src.resolve("style.css")).doesNotExist();
        assertThat(trace.snapshot().path("agents")).filteredOn(item -> !"lead".equals(item.path("agent").asText()))
                .hasSize(2).allSatisfy(item -> assertThat(item.path("status").asText()).isEqualTo("cancelled"));
    }

    private SiteBrief brief() {
        return model.brief(BUILD, "做一家咖啡馆的官网", "", trace);
    }

    private String generate(SiteBrief brief, String diagnostic) {
        return model.generate(new SiteModel.Job(BUILD, brief, "multi_file", "做一家咖啡馆的官网", "", null, src, "[]",
                diagnostic, false), output, trace);
    }

    private void answer(String agent, String text) {
        answers.computeIfAbsent(agent, key -> new ArrayDeque<>()).add(text);
    }

    private String read(String file) throws IOException {
        return Files.readString(src.resolve(file));
    }

    private static String fence(String language, String code) {
        return "```" + language + "\n" + code + "\n```";
    }

    private static String agent(ChatRequest request) {
        String prompt = ((SystemMessage) request.messages().getFirst()).text();
        if (prompt.contains("你是建站小组的主 agent")) return "lead";
        if (prompt.contains("你是建站小组的 HTML")) return "html";
        if (prompt.contains("你是建站小组的 CSS")) return "css";
        return prompt.contains("你是建站小组的 JavaScript") ? "js" : "site";
    }
}
