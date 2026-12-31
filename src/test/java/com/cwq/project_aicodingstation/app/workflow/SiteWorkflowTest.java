package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.ai.AICodeGeneratorServiceFactory;
import com.cwq.project_aicodingstation.ai.guardrail.PromptGuard;
import com.cwq.project_aicodingstation.ai.memory.ChatMemorySummarizer;
import com.cwq.project_aicodingstation.ai.ratelimit.AiCallRateLimiter;
import com.cwq.project_aicodingstation.app.config.AppDeployConfig;
import com.cwq.project_aicodingstation.app.dto.AppChatGenCodeRequest;
import com.cwq.project_aicodingstation.app.workflow.build.SiteBuilder;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel;
import com.cwq.project_aicodingstation.chat.service.ChatHistoryService;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import com.cwq.project_aicodingstation.user.vo.UserLoginVO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SiteWorkflowTest {
    @TempDir Path root;
    final SiteModel model = mock(SiteModel.class);
    final SiteBuilder builder = mock(SiteBuilder.class);
    final AICodeGeneratorServiceFactory memory = mock(AICodeGeneratorServiceFactory.class);
    final ChatHistoryService history = mock(ChatHistoryService.class);
    final ChatMemorySummarizer summaries = mock(ChatMemorySummarizer.class);
    final UserLoginVO user = new UserLoginVO();
    JdbcTemplate db;
    SiteRuns runs;
    SiteAccess access;
    SiteVersions versions;
    SiteWorkflowOrchestrator workflow;

    @BeforeEach
    void setup() throws Exception {
        user.setId(10L);
        var mysql = new JdbcDataSource();
        mysql.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        var flex = new com.mybatisflex.core.datasource.FlexDataSource("dataSource", mysql);
        var sessions = mock(org.apache.ibatis.session.SqlSessionFactory.class, RETURNS_DEEP_STUBS);
        when(sessions.getConfiguration().getEnvironment().getDataSource()).thenReturn(flex);
        access = new SiteAccess(mysql, sessions, "1");
        db = access.db;
        JdbcTemplate historyDb = new JdbcTemplate(flex);
        db.execute("create table app(id bigint primary key, user_id bigint, code_gen_type varchar(16), is_deleted int)");
        db.execute("create table chat_session(id bigint primary key, app_id bigint, user_id bigint, is_deleted int)");
        db.execute("""
                create table chat_history(id bigint primary key, app_id bigint, session_id bigint, user_id bigint,
                message_type varchar(8), message varchar, parent_id bigint, is_deleted int default 0,
                create_time timestamp default current_timestamp)
                """);
        db.update("insert into app values (1,10,'html',0)");
        db.update("insert into chat_session values(2,1,10,0),(3,1,10,0)");
        String ddl = Files.readString(Path.of("sql/010_site_workflow.sql"));
        String traceDdl = Files.readString(Path.of("sql/012_site_run_trace.sql"));
        ddl = (ddl.substring(ddl.indexOf("CREATE TABLE"), ddl.indexOf("-- Full-file"))
                + traceDdl.substring(traceDdl.indexOf("CREATE TABLE")))
                .replace(" CHARACTER SET ascii COLLATE ascii_bin", "").replace(" ENGINE=InnoDB DEFAULT CHARSET=utf8mb4", "");
        for (String statement : ddl.split(";")) if (!statement.isBlank()) db.execute(statement);
        AtomicLong id = new AtomicLong(100);
        when(history.addMessage(anyLong(), anyLong(), anyString(), anyString(), anyLong())).thenAnswer(call -> {
            long next = id.incrementAndGet();
            historyDb.update("insert into chat_history(id,app_id,session_id,user_id,message_type,message) values(?,?,?,?,?,?)",
                    next,call.getArgument(0),call.getArgument(1),call.getArgument(4),call.getArgument(3),call.getArgument(2));
            return next;
        });
        versions = new SiteVersions(access, builder, new AppDeployConfig(), root.toString(), "http://127.0.0.1:8090");
        when(summaries.recallApp(anyLong())).thenReturn("");
        when(summaries.withMemory(any(), any())).thenAnswer(c -> {
            String body = c.getArgument(0);
            return body == null ? "" : body;
        });
        var proxy = new ProxyFactory(new SiteRuns(access, history, versions, summaries));
        proxy.addAdvice(new TransactionInterceptor(new com.mybatisflex.spring.FlexTransactionManager(),
                new AnnotationTransactionAttributeSource()));
        runs = (SiteRuns) proxy.getProxy();
        workflow = new SiteWorkflowOrchestrator(runs, versions, builder, model, mock(PromptGuard.class),
                mock(AiCallRateLimiter.class), memory, new com.cwq.project_aicodingstation.config.JsonConfig()
                        .jacksonObjectMapper(new org.springframework.http.converter.json.Jackson2ObjectMapperBuilder()), 30, 2);
        when(model.route(anyString(), anyBoolean(), any(), any())).thenAnswer(c -> new SiteModel.Plan(
                c.getArgument(1, Boolean.class) ? "MODIFY" : "GENERATE", false, "", List.of(), List.of()));
        when(model.collect(any(), any(), any(), any())).thenReturn("[]");
        when(model.generate(any(), any(), any()))
                .thenAnswer(c -> {
                    SiteModel.Job job = c.getArgument(0);
                    Path src = job.src();
                    String body = job.message();
                    if (Files.exists(src.resolve("index.html"))) body = Files.readString(src.resolve("index.html")) + body;
                    Files.writeString(src.resolve("index.html"), body);
                    c.<SiteModel.Output>getArgument(1).delta("site", body);
                    return body;
                });
        when(builder.build(any(), any(), any())).thenAnswer(c -> {
            Path src = c.getArgument(0), dist = c.getArgument(1);
            c.getArgument(2, Runnable.class).run();
            Files.createDirectories(dist);
            Files.copy(src.resolve("index.html"), dist.resolve("index.html"));
            return "digest";
        });
    }

    @AfterEach void close() { if (workflow != null) workflow.shutdown(); }

    private AppChatGenCodeRequest request(String text, Long base) {
        var req = new AppChatGenCodeRequest();
        req.setAppId(1L);
        req.setSessionId(2L);
        req.setRequestId("id-" + text);
        req.setMessage(text);
        req.setBaseMessageId(base);
        return req;
    }

    private List<String> execute(AppChatGenCodeRequest req) {
        return workflow.stream(req, user).map(ServerSentEvent::event).collectList().block(Duration.ofSeconds(15));
    }

    @Test void eventsKeepNumericSequenceAndReasoningIsCommitted() throws Exception {
        doAnswer(c -> {
            Files.writeString(c.<SiteModel.Job>getArgument(0).src().resolve("index.html"), "page");
            c.<SiteModel.Output>getArgument(1).thought("site", "think");
            return "page";
        }).when(model).generate(any(), any(), any());
        when(history.addMessage(anyLong(), anyLong(), anyString(), eq("ai"), anyLong(), eq("think"))).thenAnswer(c -> {
            db.update("insert into chat_history(id,app_id,session_id,user_id,message_type,message) values(900,1,2,10,'ai','page')");
            return 900L;
        });
        var events = workflow.stream(request("A", null), user).mapNotNull(ServerSentEvent::data)
                .collectList().block(Duration.ofSeconds(15));
        var json = new ObjectMapper();
        for (String event : events) assertThat(json.readTree(event).path("seq").isInt()).isTrue();
        assertThat(events).anyMatch(event -> event.contains("\"r\":\"think\""));
        assertThat(db.queryForObject("select parent_id from chat_history where id=900", Long.class)).isEqualTo(101L);
    }

    @Test void successfulRepairIsCommittedOnlyOnceAndCanBeReplayed() {
        var req = request("v1", null);
        doThrow(new SiteModel.InvalidCode("invalid JS")).doReturn("ok").when(builder).build(any(),any(),any());
        assertThat(execute(req)).containsSubsequence("started","delta","retry","reset","delta","result","done");
        assertThat(execute(req)).containsExactly("result","done");
        assertThat(runs.status(1,10,req.getRequestId())).containsEntry("attempt",2).containsEntry("messageId","102");
        assertThat(db.queryForObject("select count(*) from chat_history", Integer.class)).isEqualTo(2);
        assertThat(versions.list(1,2)).hasSize(1);
        req.setMessage("changed");
        assertThatThrownBy(() -> execute(req)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> runs.status(1,99,req.getRequestId())).isInstanceOf(BusinessException.class);
    }

    @Test void ownerCanReplayTheProcessOfSuccessfulFailedAndLegacyRuns() {
        when(model.collect(any(), any(), any(), any())).thenReturn(
                "[{\"purpose\":\"首屏\",\"path\":\"assets/a.jpg\",\"originalPath\":\"https://pixabay.com/photos/a-1/\",\"source\":\"Pixabay\",\"author\":\"B\"}]");
        doThrow(new SiteModel.InvalidCode("invalid JS")).doReturn("ok").when(builder).build(any(),any(),any());
        execute(request("v1", null));
        var view = workflow.trace(1, 10, 102L, null);
        var trace = (com.fasterxml.jackson.databind.JsonNode) view.get("trace");
        assertThat(view).containsEntry("status", "SUCCEEDED").containsEntry("intent", "GENERATE").containsEntry("attempt", 2);
        assertThat(trace.path("stages")).extracting(item -> item.path("stage").asText())
                .containsSubsequence("ROUTE", "CONTEXT", "ASSETS", "GENERATE", "BUILD", "REPAIR", "BUILD", "COMMIT");
        assertThat(trace.path("stages")).extracting(item -> item.path("stage").asText() + item.path("attempt").asInt())
                .containsSubsequence("ASSETS0", "GENERATE1", "BUILD1", "REPAIR2", "BUILD2");
        assertThat(trace.at("/repairs/0/reason").asText()).isEqualTo("invalid JS");
        assertThat(trace.at("/checks/smoke").asText()).isEqualTo("passed");
        assertThat(trace.at("/assets/0/page").asText()).isEqualTo("https://pixabay.com/photos/a-1/");
        assertThat(trace.toString()).doesNotContain(root.toString(), "assets/a.jpg");
        assertThat(workflow.trace(1, 10, null, "id-v1")).containsEntry("runId", view.get("runId"));
        assertThatThrownBy(() -> workflow.trace(1, 99, 102L, null)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> workflow.trace(1, 99, null, "id-v1")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> workflow.trace(1, 10, null, null)).isInstanceOf(BusinessException.class);

        doThrow(new SiteModel.InvalidCode("same")).when(builder).build(any(),any(),any());
        execute(request("v2", 102L));
        assertThat(workflow.trace(1, 10, null, "id-v2")).containsEntry("status", "FAILED").containsKey("trace");

        db.update("delete from site_run_trace");
        assertThat(workflow.trace(1, 10, 102L, null)).doesNotContainKey("trace").containsKeys("assets", "validation");
        db.update("insert into chat_history(id,app_id,session_id,user_id,message_type,message) values(50,1,2,10,'ai','old')");
        assertThat(workflow.trace(1, 10, 50L, null)).doesNotContainKeys("trace", "assets");
        assertThatThrownBy(() -> workflow.trace(1, 99, 50L, null)).isInstanceOf(BusinessException.class);
    }

    @Test void losingTheProcessRecordDoesNotLoseTheSite() {
        db.execute("drop table site_run_trace");
        assertThat(execute(request("A", null))).contains("result", "done");
        assertThat(versions.list(1, 2)).hasSize(1);
    }

    @Test void teamStagesRunOnlyWhenNeededAndResetNamesTheAgentsToRedo() {
        when(model.usesTeam(any(), any())).thenReturn(true);
        when(model.needsResearch(anyString(), any())).thenReturn(true);
        when(model.research(anyString(), any(), any())).thenReturn("{}");
        when(model.pending(any())).thenReturn(List.of("css"));
        doThrow(new SiteModel.InvalidCode("style.css：截断")).doReturn("ok").when(builder).build(any(),any(),any());
        var frames = workflow.stream(request("A", null), user).filter(e -> e.data() != null)
                .collectList().block(Duration.ofSeconds(15));
        assertThat(frames).filteredOn(e -> "stage".equals(e.event())).extracting(ServerSentEvent::data)
                .anyMatch(d -> d.contains("\"stage\":\"PLAN\"")).anyMatch(d -> d.contains("\"stage\":\"RESEARCH\""));
        assertThat(frames).filteredOn(e -> "reset".equals(e.event())).singleElement()
                .satisfies(e -> assertThat(e.data()).contains("\"agents\":[\"css\"]"));
        assertThat(frames).filteredOn(e -> "delta".equals(e.event())).allSatisfy(e -> assertThat(e.data()).contains("\"agent\":\"site\""));
    }

    @Test void branchUsesOnlyAncestorSourceAndRetainsAllHistory() throws Exception {
        assertThat(execute(request("A",null))).contains("result");
        assertThat(execute(request("B",102L))).contains("result");
        assertThat(execute(request("C",104L))).contains("result");
        assertThat(execute(request("D",102L))).contains("result");
        assertThat(versions.list(1,2)).extracting(SiteVersions.View::messageId).containsExactly("102","104","106","108");
        assertThat(Files.readString(versions.download(1,108L).resolve("index.html"))).isEqualTo("AD");
        assertThat(Files.readString(versions.download(1,106L).resolve("index.html"))).isEqualTo("ABC");
        var retry = request("E",null);
        retry.setRetryOf(107L);
        var run = runs.begin(retry,10,"E");
        assertThat(run.base()).isEqualTo(102L);
        assertThat(runs.context(run)).isEqualTo("A");
        assertThatThrownBy(() -> versions.require(1,3L,102)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> access.requireLegacy(1L)).isInstanceOf(BusinessException.class);
    }

    @Test void repeatedInvalidOutputDoesNotAdvanceHead() {
        execute(request("A",null));
        doThrow(new SiteModel.InvalidCode("same")).when(builder).build(any(),any(),any());
        assertThat(execute(request("B",102L))).containsOnlyOnce("retry").endsWith("failed").doesNotContain("done","result");
        assertThat(db.queryForObject("select edit_id from site_state", Long.class)).isEqualTo(102L);
        assertThat(db.queryForObject("select count(*) from chat_history", Integer.class)).isEqualTo(2);
    }

    @Test void cancelAndConcurrentHeadCannotCommitLate() {
        var stale = runs.begin(request("B",null),10,"b");
        var cancelled = runs.begin(request("C",null),10,"c");
        workflow.cancel(1,10,"id-C");
        assertThatThrownBy(() -> runs.commit(cancelled,"C","answer",false,null)).isInstanceOf(CancellationException.class);
        assertThat(db.queryForObject("select count(*) from chat_history", Integer.class)).isZero();
        execute(request("A",null));
        assertThatThrownBy(() -> runs.commit(stale, "B", "answer", false,
                new SiteVersions.Candidate(stale.id(),"digest","[]",1))).isInstanceOf(BusinessException.class);
        assertThat(versions.list(1,2)).hasSize(1);
    }

    @Test void databaseFailureAfterFirstMessageRollsBackBothAndDoesNotEmitDone() {
        doThrow(new IllegalStateException("db unavailable")).when(history)
                .addMessage(anyLong(),anyLong(),anyString(),eq("ai"),anyLong());
        assertThat(execute(request("A",null))).endsWith("failed").doesNotContain("result","done");
        assertThat(db.queryForObject("select count(*) from chat_history", Integer.class)).isZero();
        assertThat(versions.list(1,2)).isEmpty();
    }

    @Test void deploymentOnlyDoesNotGenerateOrPublish() {
        execute(request("A",null));
        when(model.route(eq("publish"), eq(true), any(), any())).thenReturn(new SiteModel.Plan("DEPLOY",true,"",List.of(),List.of()));
        assertThat(execute(request("publish",102L))).contains("result").doesNotContain("delta");
        assertThat(runs.status(1,10,"id-publish")).containsEntry("deployMessageId","102").doesNotContainKey("previewUrl");
        assertThat(versions.list(1,2)).hasSize(1);
        assertThat(db.queryForObject("select release_id from site_state",String.class)).isNull();
        verify(builder).build(any(),any(),any());
    }

    @Test void restartExpiresOnlyAbandonedWorkAndCannotCommitLate() {
        var orphan = runs.begin(request("orphan", null),10,"first");
        runs.begin(request("active", null),10,"second");
        db.update("update site_run set created_at=timestampadd(minute,-10,current_timestamp) where run_id=?", orphan.id());
        new SiteMaintenance(access, versions, 420, root.resolve("jobs").toString()).expire();
        assertThat(runs.status(1,10,"id-orphan")).containsEntry("errorCode","EXPIRED").containsEntry("status","FAILED");
        assertThat(runs.status(1,10,"id-active")).containsEntry("status","RUNNING");
        assertThatThrownBy(() -> runs.commit(orphan,"late","answer",false,null)).isInstanceOf(CancellationException.class);
        assertThat(db.queryForObject("select count(*) from chat_history", Integer.class)).isZero();
        verifyNoInteractions(model);
    }

    @Test void failedCacheInvalidationPreservesCommittedResultAndDatabaseContext() {
        doThrow(new IllegalStateException("cache offline")).when(memory).invalidateCommittedSession(2L);
        var req = request("coffee",null);
        var events = workflow.stream(req,user).mapNotNull(ServerSentEvent::data).collectList().block(Duration.ofSeconds(15));
        assertThat(events).anyMatch(data -> data.contains("\"stage\":\"SMOKE\""));
        assertThat(execute(req)).containsExactly("result","done");
        verify(memory).invalidateCommittedSession(2L);
        assertThat(runs.context(runs.begin(request("green",102L),10,"new"))).isEqualTo("coffee");
    }

    @Test void contextIncludesOverflowSummary() {
        execute(request("coffee",null));
        when(summaries.recallApp(2L)).thenReturn("第一轮要求海军蓝");
        when(summaries.withMemory(any(), any())).thenAnswer(c -> {
            String body = c.getArgument(0);
            String summary = c.getArgument(1);
            if (summary == null || summary.isBlank()) return body == null ? "" : body;
            return "【长期记忆，后续轮次仍需遵守】\n" + summary + (body == null || body.isBlank() ? "" : "\n\n" + body);
        });
        assertThat(runs.context(runs.begin(request("green",102L),10,"memory"))).contains("第一轮要求海军蓝").contains("coffee");
    }
}
