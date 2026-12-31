package com.cwq.project_aicodingstation.ai.memory;

import com.cwq.project_aicodingstation.config.MyRedisProperties;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChatMemorySummarizerTest {
    JdbcTemplate db;
    ChatModel model;
    ChatMemorySummarizer summarizer;
    Map<String, String> cache;
    List<String> prompts;
    AtomicInteger calls;

    @BeforeEach
    void setup() {
        var mysql = new JdbcDataSource();
        mysql.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        db = new JdbcTemplate(mysql);
        db.execute("""
                create table chat_history(
                  id bigint primary key, session_id bigint, message_type varchar(8),
                  message varchar, is_deleted int default 0, create_time timestamp default current_timestamp)
                """);
        db.execute("""
                create table agent_chat_message(
                  id bigint primary key, session_id bigint, message_type varchar(8),
                  message varchar, is_deleted int default 0, create_time timestamp default current_timestamp)
                """);
        db.execute("""
                create table chat_memory_summary(
                  scope varchar(16), session_id bigint, summarized_until_id bigint, summary varchar,
                  primary key(scope, session_id))
                """);
        cache = new HashMap<>();
        prompts = new ArrayList<>();
        calls = new AtomicInteger();
        model = mock(ChatModel.class);
        when(model.chat(any(ChatRequest.class))).thenAnswer(call -> {
            calls.incrementAndGet();
            ChatRequest request = call.getArgument(0);
            prompts.add(request.messages().getLast().toString());
            return ChatResponse.builder().aiMessage(AiMessage.from("{\"summary\":\"摘要：记住早期约束\"}")).build();
        });
        summarizer = new ChatMemorySummarizer(mysql, redis(), model, redisProperties());
    }

    @Test
    void underWindowDoesNotCallSummaryModel() {
        fillApp(7, 20, false);
        assertThat(summarizer.recallApp(7L)).isEmpty();
        assertThat(calls.get()).isZero();
    }

    @Test
    void overflowSummarizesAndReinjectsOnNextTurn() {
        fillApp(7, 22, false);
        assertThat(summarizer.recallApp(7L)).isEqualTo("摘要：记住早期约束");
        assertThat(calls.get()).isEqualTo(1);
        assertThat(summarizer.withMemory("继续改颜色", summarizer.recallApp(7L)))
                .contains("摘要：记住早期约束")
                .contains("继续改颜色");
        assertThat(calls.get()).isEqualTo(1);
        assertThat(db.queryForObject("select summary from chat_memory_summary where scope='app' and session_id=7",
                String.class)).isEqualTo("摘要：记住早期约束");
    }

    @Test
    void agentAndAppWindowsStayIndependent() {
        fillAgent(9, 22, false);
        fillApp(9, 22, false);
        assertThat(summarizer.recallAgent(9L)).isEmpty();
        assertThat(summarizer.recallApp(9L)).isEqualTo("摘要：记住早期约束");
        fillAgent(9, 32, false);
        assertThat(summarizer.recallAgent(9L)).isEqualTo("摘要：记住早期约束");
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void agentAndAppSummariesStayIsolated() {
        fillAgent(3, 32, false);
        fillApp(3, 22, false);
        when(model.chat(any(ChatRequest.class))).thenAnswer(call -> {
            calls.incrementAndGet();
            ChatRequest request = call.getArgument(0);
            String text = request.messages().getLast().toString();
            prompts.add(text);
            String summary = text.contains("agent-fact") ? "智能体摘要" : "应用摘要";
            return ChatResponse.builder().aiMessage(AiMessage.from("{\"summary\":\"" + summary + "\"}")).build();
        });
        db.update("update agent_chat_message set message='agent-fact' where id=1");
        db.update("update chat_history set message='app-fact' where id=1");
        assertThat(summarizer.recallAgent(3L)).isEqualTo("智能体摘要");
        assertThat(summarizer.recallApp(3L)).isEqualTo("应用摘要");
        assertThat(cache.get(ChatMemorySummarizer.redisKey("agent", 3))).contains("智能体摘要");
        assertThat(cache.get(ChatMemorySummarizer.redisKey("app", 3))).contains("应用摘要");
    }

    @Test
    void rewriteInvalidatesOldSummary() {
        fillApp(7, 22, false);
        assertThat(summarizer.recallApp(7L)).isEqualTo("摘要：记住早期约束");
        db.update("delete from chat_history where session_id=7 and id>2");
        summarizer.invalidateApp(7L);
        assertThat(db.queryForObject("select count(*) from chat_memory_summary where session_id=7", Integer.class))
                .isZero();
        assertThat(cache).doesNotContainKey(ChatMemorySummarizer.redisKey("app", 7));
        assertThat(summarizer.recallApp(7L)).isEmpty();
    }

    @Test
    void summaryFailureKeepsPreviousSummaryAndDoesNotThrow() {
        fillApp(7, 22, false);
        assertThat(summarizer.recallApp(7L)).isEqualTo("摘要：记住早期约束");
        fillApp(7, 24, false);
        when(model.chat(any(ChatRequest.class))).thenThrow(new IllegalStateException("model down"));
        assertThat(summarizer.recallApp(7L)).isEqualTo("摘要：记住早期约束");
    }

    @Test
    void summaryFailureWithoutPreviousFallsBackToWindowOnly() {
        fillApp(7, 22, false);
        when(model.chat(any(ChatRequest.class))).thenThrow(new IllegalStateException("model down"));
        assertThat(summarizer.recallApp(7L)).isEmpty();
    }

    @Test
    void siteSummaryInputDropsFullHtml() {
        fillApp(7, 22, false);
        db.update("update chat_history set message=? where id=1", "第一轮要做音箱介绍页，主色必须是海军蓝");
        db.update("update chat_history set message=? where id=2",
                "<html><body>" + "页面源码".repeat(80) + "</body></html>");
        summarizer.recallApp(7L);
        assertThat(prompts).isNotEmpty();
        assertThat(prompts.getFirst()).contains("第一轮要做音箱介绍页，主色必须是海军蓝");
        assertThat(prompts.getFirst()).doesNotContain("<html>");
        assertThat(prompts.getFirst()).doesNotContain("页面源码页面源码");
    }

    @Test
    void incrementalSummaryOnlySendsNewOverflow() {
        fillApp(7, 22, false);
        db.update("update chat_history set message='早期事实ZX-4419' where id=1");
        summarizer.recallApp(7L);
        fillApp(7, 24, false);
        db.update("update chat_history set message='后来补充了营业时间' where id=3");
        summarizer.recallApp(7L);
        assertThat(prompts).hasSize(2);
        assertThat(prompts.get(1)).contains("已有摘要");
        assertThat(prompts.get(1)).contains("后来补充了营业时间");
        assertThat(prompts.get(1)).doesNotContain("早期事实ZX-4419");
    }

    private void fillApp(long sessionId, int count, boolean trailingUser) {
        fill("chat_history", sessionId, count, trailingUser);
    }

    private void fillAgent(long sessionId, int count, boolean trailingUser) {
        fill("agent_chat_message", sessionId, count, trailingUser);
    }

    private void fill(String table, long sessionId, int count, boolean trailingUser) {
        db.update("delete from " + table + " where session_id=?", sessionId);
        for (int i = 1; i <= count; i++) {
            String type = i % 2 == 1 ? "user" : "ai";
            db.update("insert into " + table + "(id,session_id,message_type,message) values(?,?,?,?)",
                    i, sessionId, type, type + "-" + i);
        }
        if (trailingUser) {
            db.update("insert into " + table + "(id,session_id,message_type,message) values(?,?,?,?)",
                    count + 1L, sessionId, "user", "current");
        }
    }

    private StringRedisTemplate redis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.get(anyString())).thenAnswer(call -> cache.get(call.getArgument(0)));
        doAnswer(call -> {
            cache.put(call.getArgument(0), call.getArgument(1));
            return null;
        }).when(ops).set(anyString(), anyString(), any(Duration.class));
        when(redis.delete(anyString())).thenAnswer(call -> cache.remove(call.getArgument(0)) != null);
        return redis;
    }

    private static MyRedisProperties redisProperties() {
        MyRedisProperties properties = new MyRedisProperties();
        properties.setTtl(3600);
        return properties;
    }
}
