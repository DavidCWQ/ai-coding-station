package com.cwq.project_aicodingstation.ai;

import com.cwq.project_aicodingstation.ai.memory.ChatMemorySummarizer;
import com.cwq.project_aicodingstation.chat.service.ChatHistoryService;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.cwq.project_aicodingstation.ai.utils.DeepSeekThinking;
import dev.langchain4j.community.store.memory.chat.redis.RedisChatMemoryStore;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.service.AiServices;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

@Slf4j
@Configuration
public class AICodeGeneratorServiceFactory {

    @Resource
    private ChatModel myChatModel;

    @Resource
    private StreamingChatModel myStreamingChatModel;

    @Resource
    private ChatHistoryService chatHistoryService;

    @Resource
    private RedisChatMemoryStore redisChatMemoryStore;

    @Resource
    private ChatMemorySummarizer chatMemorySummarizer;

    private record ServiceKey(long sessionId, boolean reasoning) {}

    /**
     * 本地缓存。思考开关不同时分开缓存，避免沿用上一次请求的模型参数。
     */
    private final Cache<ServiceKey, AICodeGeneratorService> serviceCache =
            Caffeine.newBuilder()
                    .maximumSize(1000)
                    .expireAfterWrite(Duration.ofMinutes(30))
                    .expireAfterAccess(Duration.ofMinutes(10))
                    .build();

    /**
     * 创建 Service Core
     */
    private AICodeGeneratorService createService(ServiceKey key) {
        Long sessionId = key.sessionId();
        boolean reasoning = key.reasoning();

        log.info("Creating AI Service, sessionId={}", sessionId);

        // 根据 sessionId 构建独立的对话记忆
        MessageWindowChatMemory chatMemory =
                MessageWindowChatMemory.builder()
                        .id("session:" + sessionId) // Based on sessionId
                        .chatMemoryStore(redisChatMemoryStore)
                        .maxMessages(20)
                        .build();

        // 从 DB 加载历史对话到记忆中（按 sessionId）
        chatHistoryService.loadChatHistoryToMemory(sessionId, chatMemory, 20);
        chatMemorySummarizer.recallApp(sessionId);

        return AiServices.builder(AICodeGeneratorService.class)
                .chatModel(myChatModel)
                .streamingChatModel(myStreamingChatModel)
                .chatMemory(chatMemory)
                .chatRequestTransformer(request -> DeepSeekThinking.apply(request, reasoning))
                .build();
    }

    /**
     * 获取 AI Service (基于 sessionId)
     * <p>
     * 数据加载肯定是耗时操作，所以我们引入了本地缓存（含金量++）
     * </p>
     */
    public AICodeGeneratorService getAICodeGeneratorService(Long sessionId) {
        return getAICodeGeneratorService(sessionId, false);
    }

    public AICodeGeneratorService getAICodeGeneratorService(Long sessionId, boolean reasoning) {
        return serviceCache.get(new ServiceKey(sessionId, reasoning), this::createService);
    }

    /**
     * 重新生成前丢掉这份会话的记忆缓存，下次从数据库重新装载。
     */
    public void evict(Long sessionId) {
        if (sessionId == null) {
            return;
        }
        serviceCache.invalidate(new ServiceKey(sessionId, false));
        serviceCache.invalidate(new ServiceKey(sessionId, true));
    }

    /** V2 reconstructs context from the selected version, never from stale v1 turns. */
    public void invalidateCommittedSession(Long sessionId) {
        evict(sessionId);
        redisChatMemoryStore.deleteMessages("session:" + sessionId);
    }

    @Bean // 默认提供一个 Bean
    public AICodeGeneratorService aiCodeGeneratorService() {
        return getAICodeGeneratorService(0L);
    }

}
