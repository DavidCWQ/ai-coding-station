package com.cwq.project_aicodingstation.app.workflow.model;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.langchain4j.model.chat.response.ChatResponse;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.Function;

/** 一次任务的可展示过程。只收摘要，不收提示词、思考内容、密钥或服务器路径。可由多个子 agent 同时写入。 */
public final class SiteTrace {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final ObjectNode data = JSON.createObjectNode();
    private final Consumer<String> changed;
    private int attempt;

    public SiteTrace() {
        this(agent -> {});
    }

    /** changed 在 agent 开始和结束时收到它的名字，调用时不持有本对象的锁。 */
    public SiteTrace(Consumer<String> changed) {
        this.changed = changed;
        for (String list : List.of("stages", "agents", "repairs", "assets")) data.putArray(list);
    }

    public synchronized ObjectNode snapshot() {
        return data.deepCopy();
    }

    public synchronized void attempt(int value) {
        attempt = value;
        data.remove("checks");
    }

    public synchronized void intent(String intent) {
        data.put("intent", intent);
    }

    public synchronized void options(List<String> options) {
        var list = data.putArray("options");
        if (options == null) return;
        options.stream().limit(4).forEach(item -> list.add(clip(item, 80)));
    }

    public synchronized void stage(String stage, int attempt, long elapsedMs) {
        data.withArray("stages").addObject().put("stage", stage).put("attempt", attempt).put("ms", (int) elapsedMs);
    }

    public synchronized void check(String name, boolean passed) {
        data.withObject("/checks").put(name, passed ? "passed" : "failed");
    }

    /** agents 为空表示整体修复。 */
    public synchronized void repair(int attempt, String reason, List<String> agents) {
        var entry = data.withArray("repairs").addObject().put("attempt", attempt).put("reason", clip(reason, 300));
        agents.forEach(entry.putArray("agents")::add);
    }

    public synchronized void assets(String manifest) {
        var list = data.putArray("assets");
        try {
            for (JsonNode item : JSON.readTree(manifest)) list.add(asset(item));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("素材清单无效", e);
        }
    }

    public static ObjectNode asset(JsonNode item) {
        var view = JSON.createObjectNode();
        for (String field : List.of("purpose", "source", "author", "license")) view.put(field, item.path(field).asText(""));
        String page = item.path("originalPath").asText("");
        if (page.startsWith("https://")) view.put("page", page);
        return view;
    }

    synchronized void brief(SiteBrief brief) {
        data.put("mode", "team");
        var view = data.putObject("plan").put("summary", brief.summary()).put("style", brief.style());
        brief.sections().forEach(item -> view.withArray("sections").add(item.name()));
        brief.palette().forEach(view.withArray("palette")::add);
        brief.interactions().forEach(item -> view.withArray("interactions").add(item.behavior()));
    }

    synchronized void fallback(String reason) {
        data.put("mode", "single").put("fallback", clip(reason, 200));
    }

    synchronized void search(String status, List<String> queries, List<SiteSearch.Source> sources, String note) {
        var view = data.putObject("search").put("status", status);
        queries.forEach(view.putArray("queries")::add);
        var list = view.putArray("sources");
        sources.forEach(item -> list.addObject().put("title", clip(item.title(), 160)).put("url", item.url())
                .put("site", clip(item.site(), 80)).put("date", item.date()));
        if (note != null) view.put("note", note);
    }

    <T> T agent(String name, Function<Span, T> work) {
        Span span = new Span(name);
        changed.accept(name);
        try {
            T result = work.apply(span);
            span.end("done", null);
            return result;
        } catch (CancellationException e) {
            span.end("cancelled", "已停止");
            throw e;
        } catch (RuntimeException e) {
            span.end("failed", describe(e));
            throw e;
        }
    }

    static String describe(RuntimeException failure) {
        if (failure instanceof SiteModel.InvalidCode) return clip(failure.getMessage(), 200);
        if (failure.getCause() instanceof TimeoutException) return "响应超时";
        return failure instanceof IllegalArgumentException ? "输入超出限制" : "调用失败";
    }

    private static String clip(String text, int max) {
        String value = text == null ? "" : text;
        return value.substring(0, Math.min(max, value.length()));
    }

    /** 一个 agent 的一次执行，可包含多次模型调用。 */
    final class Span {
        final String name;
        private final ObjectNode entry;
        private final long started = System.nanoTime();

        private Span(String name) {
            this.name = name;
            synchronized (SiteTrace.this) {
                entry = data.withArray("agents").addObject().put("agent", name).put("attempt", attempt)
                        .put("status", "running");
            }
        }

        void usage(ChatResponse response) {
            if (response == null || response.tokenUsage() == null) return;
            var usage = response.tokenUsage();
            synchronized (SiteTrace.this) {
                add("inputTokens", usage.inputTokenCount());
                add("outputTokens", usage.outputTokenCount());
            }
        }

        private void add(String field, Integer tokens) {
            if (tokens != null) entry.put(field, entry.path(field).asInt() + tokens);
        }

        private void end(String status, String note) {
            synchronized (SiteTrace.this) {
                entry.put("status", status).put("ms", (int) ((System.nanoTime() - started) / 1_000_000));
                if (note != null) entry.put("note", note);
            }
            changed.accept(name);
        }
    }
}
