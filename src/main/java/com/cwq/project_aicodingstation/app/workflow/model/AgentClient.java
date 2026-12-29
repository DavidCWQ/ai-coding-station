package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.ai.utils.DeepSeekThinking;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;

import java.util.function.Consumer;

/** 所有建站 agent 共用的模型入口：统一预算、取消和用量记录，不保存会话。 */
final class AgentClient {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int JSON_TOKENS = 4096;
    private static final int JSON_TIMEOUT_SECONDS = 60;
    private final StreamingChatModel model;
    final int inputChars;
    private final int outputTokens;
    private final int timeoutSeconds;

    AgentClient(StreamingChatModel model, int inputChars, int outputTokens, int timeoutSeconds) {
        this.model = model;
        this.inputChars = inputChars;
        this.outputTokens = outputTokens;
        this.timeoutSeconds = timeoutSeconds;
    }

    String code(SiteTrace.Span span, String system, String input, boolean thinking,
                Consumer<String> delta, Consumer<String> reasoning) {
        if (system.length() + input.length() > inputChars) throw tooLarge();
        SiteModel.checkCancelled();
        var request = ChatRequest.builder().messages(SystemMessage.from(system), UserMessage.from(input))
                .maxOutputTokens(outputTokens).build();
        String body = new SiteStream(delta, reasoning, outputTokens, span)
                .run(model, DeepSeekThinking.apply(request, thinking), timeoutSeconds);
        SiteModel.checkCancelled();
        return body;
    }

    /** 主 agent 和搜索用的短调用。返回值仍须由调用方逐字段校验。 */
    JsonNode json(SiteTrace.Span span, String system, String input) {
        if (system.length() + input.length() > inputChars) throw tooLarge();
        SiteModel.checkCancelled();
        int tokens = Math.min(JSON_TOKENS, outputTokens);
        var request = ChatRequest.builder().messages(SystemMessage.from(system), UserMessage.from(input))
                .maxOutputTokens(tokens).responseFormat(ResponseFormat.JSON).build();
        String body = new SiteStream(ignored -> {}, ignored -> {}, tokens, span)
                .run(model, DeepSeekThinking.apply(request, false), Math.min(JSON_TIMEOUT_SECONDS, timeoutSeconds));
        SiteModel.checkCancelled();
        try {
            JsonNode node = JSON.readTree(body);
            if (node == null || !node.isObject()) throw new SiteModel.InvalidCode("未返回有效的 JSON 对象");
            return node;
        } catch (JsonProcessingException e) {
            throw new SiteModel.InvalidCode("未返回有效的 JSON 对象");
        }
    }

    static IllegalArgumentException tooLarge() {
        return new IllegalArgumentException("超出模型上下文预算，请缩小修改范围");
    }
}
