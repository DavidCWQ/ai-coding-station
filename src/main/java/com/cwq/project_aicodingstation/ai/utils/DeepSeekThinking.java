package com.cwq.project_aicodingstation.ai.utils;

import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;

import java.util.Map;

/** DeepSeek 默认开启思考。这里按请求显式开关，避免沿用模型默认值。 */
public final class DeepSeekThinking {

    private DeepSeekThinking() {}

    public static ChatRequest apply(ChatRequest request, boolean enabled) {
        var current = request.parameters();
        var parameters = OpenAiChatRequestParameters.builder()
                .overrideWith(current)
                .customParameters(Map.of("thinking", Map.of("type", enabled ? "enabled" : "disabled")))
                .build();
        return request.toBuilder().parameters(parameters).build();
    }
}
