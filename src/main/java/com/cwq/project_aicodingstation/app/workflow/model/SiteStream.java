package com.cwq.project_aicodingstation.app.workflow.model;

import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.model.output.FinishReason;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/** 每次调用单独的流，回调仅转发正文和思考，不访问候选文件或会话。 */
@Slf4j
final class SiteStream implements StreamingChatResponseHandler {
    private final String runId = MDC.get("siteRun");

    static void recordUsage(String run, SiteTrace.Span span, ChatResponse response) {
        if (response == null || response.tokenUsage() == null) return;
        span.usage(response);
        var usage = response.tokenUsage();
        log.info("site run={} operation={} model={} inputTokens={} outputTokens={}", run, span.name,
                response.modelName(), usage.inputTokenCount(), usage.outputTokenCount());
    }
    private final CompletableFuture<String> result = new CompletableFuture<>();
    private final StringBuilder body = new StringBuilder();
    private final Consumer<String> delta;
    private final Consumer<String> reasoning;
    private final long maxChars;
    private long reasoningChars;
    private final SiteTrace.Span span;
    private volatile StreamingHandle handle;

    SiteStream(Consumer<String> delta, Consumer<String> reasoning, int tokens, SiteTrace.Span span) {
        this.span = span;
        this.delta = delta;
        this.reasoning = reasoning;
        this.maxChars = 8L * tokens;
    }

    String run(StreamingChatModel model, ChatRequest request, int timeoutSeconds) {
        try {
            model.chat(request, this);
            return result.get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException("已取消模型流");
        } catch (TimeoutException e) {
            throw new IllegalStateException("模型响应超时", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException failure) throw failure;
            throw new IllegalStateException("模型调用失败", e.getCause());
        } finally {
            if (!result.isDone()) result.cancel(false);
            if (result.isCompletedExceptionally()) cancelStream();
        }
    }

    @Override
    public synchronized void onPartialThinking(PartialThinking thinking, PartialThinkingContext context) {
        handle = context.streamingHandle();
        if (result.isDone()) {
            cancelStream();
            return;
        }
        String text = thinking.text();
        if (text == null || text.isEmpty() || reasoningChars + text.length() > maxChars) return;
        reasoningChars += text.length();
        try {
            reasoning.accept(text);
        } catch (RuntimeException failure) {
            result.completeExceptionally(failure);
            cancelStream();
        }
    }

    @Override
    public void onPartialResponse(PartialResponse part, PartialResponseContext context) {
        handle = context.streamingHandle();
        if (result.isDone()) cancelStream();
        else onPartialResponse(part.text());
    }

    @Override
    public synchronized void onPartialResponse(String text) {
        if (result.isDone() || text == null || text.isEmpty()) return;
        try {
            if (body.length() + (long) text.length() > maxChars) {
                throw new IllegalStateException("模型输出超出预算，请缩小修改范围");
            }
            delta.accept(text);
            body.append(text);
        } catch (RuntimeException failure) {
            result.completeExceptionally(failure);
            cancelStream();
        }
    }

    @Override
    public synchronized void onCompleteResponse(ChatResponse response) {
        if (result.isDone()) return;
        recordUsage(runId, span, response);
        if (response != null && response.finishReason() == FinishReason.LENGTH) {
            result.completeExceptionally(new SiteModel.InvalidCode("模型输出被截断，请精简并完整输出受影响文件"));
            return;
        }
        if (body.isEmpty() && response != null && response.aiMessage() != null) {
            onPartialResponse(response.aiMessage().text());
        }
        result.complete(body.toString());
    }

    @Override
    public void onError(Throwable error) {
        result.completeExceptionally(error);
    }

    private void cancelStream() {
        StreamingHandle current = handle;
        if (current != null && !current.isCancelled()) current.cancel();
    }
}
