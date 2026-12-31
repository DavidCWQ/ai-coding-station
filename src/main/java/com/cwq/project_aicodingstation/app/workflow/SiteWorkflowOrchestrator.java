package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.ai.AICodeGeneratorServiceFactory;
import com.cwq.project_aicodingstation.ai.guardrail.PromptGuard;
import com.cwq.project_aicodingstation.ai.ratelimit.AiCallRateLimiter;
import com.cwq.project_aicodingstation.app.dto.AppChatGenCodeRequest;
import com.cwq.project_aicodingstation.app.version.CodeVersionFiles;
import com.cwq.project_aicodingstation.app.workflow.SiteRuns.Run;
import com.cwq.project_aicodingstation.app.workflow.build.SiteBuilder;
import com.cwq.project_aicodingstation.app.workflow.model.SiteBrief;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.Plan;
import com.cwq.project_aicodingstation.app.workflow.model.SiteTrace;
import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BaseException;
import com.cwq.project_aicodingstation.common.utils.BusinessAssert;
import com.cwq.project_aicodingstation.user.vo.UserLoginVO;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Only the outer workflow can publish a result. A disconnected SSE client is not a cancellation. */
@Service
@Slf4j
public class SiteWorkflowOrchestrator {
    private final SiteRuns runs;
    private final SiteVersions versions;
    private final SiteBuilder builder;
    private final SiteModel model;
    private final PromptGuard guard;
    private final AiCallRateLimiter limiter;
    private final AICodeGeneratorServiceFactory memory;
    private final ObjectMapper json;
    private final int timeout;
    private final Semaphore slots;
    private final Map<String,Thread> active = new ConcurrentHashMap<>();
    private final Map<String,SiteTrace> traces = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().daemon().name("site-timer-", 0).factory());

    public SiteWorkflowOrchestrator(SiteRuns runs, SiteVersions versions, SiteBuilder builder, SiteModel model,
                                    PromptGuard guard, AiCallRateLimiter limiter, AICodeGeneratorServiceFactory memory,
                                    ObjectMapper json, @Value("${site.timeout-seconds:420}") int timeout,
                                    @Value("${site.concurrency:3}") int concurrency) {
        this.runs = runs;
        this.versions = versions;
        this.builder = builder;
        this.model = model;
        this.guard = guard;
        this.limiter = limiter;
        this.memory = memory;
        this.json = json;
        this.timeout = timeout;
        this.slots = new Semaphore(concurrency);
    }

    public Flux<ServerSentEvent<String>> stream(AppChatGenCodeRequest req, UserLoginVO user) {
        BusinessAssert.requireTrue(req.getRequestId() != null && req.getRequestId().matches("[a-zA-Z0-9:_-]{1,96}"),
                ErrorCode.PARAMS_INVALID, "请求 ID 无效");
        guard.check(req.getMessage(), user.getId(), "site");
        if (req.getSelectedElement() != null) {
            BusinessAssert.requireTrue(req.getSelectedElement().isObject() && req.getSelectedElement().toString().length() <= 8000,
                    ErrorCode.PARAMS_INVALID, "选区过大或格式错误");
            guard.check(req.getSelectedElement().toString(), user.getId(), "site-selection");
        }
        String hash;
        try {
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(req)));
        } catch (JsonProcessingException | NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        Run run = runs.begin(req, user.getId(), hash);
        if (run.fresh()) {
            try {
                limiter.acquire(user.getId());
            } catch (BaseException e) {
                runs.stop(run.id(), false, "LIMIT", e.getMessage());
                throw e;
            }
        }
        AtomicBoolean claimed = new AtomicBoolean();
        return Flux.create(sink -> {
            Execution task = new Execution(run, req, sink);
            if (!run.fresh() || !claimed.compareAndSet(false, true)) {
                task.finish();
                return;
            }
            if (!slots.tryAcquire()) {
                runs.stop(run.id(), false, "BUSY", "建站任务繁忙，请稍后重试");
                task.finish();
                return;
            }
            Thread worker = Thread.ofVirtual().name("site-" + run.id()).unstarted(task);
            active.put(run.id(), worker);
            traces.put(run.id(), task.trace);
            worker.start();
        });
    }

    public Map<String,Object> cancel(long app, long user, String request) {
        String id = (String) runs.status(app, user, request).get("runId");
        if (runs.stop(id, true, "CANCELLED", "已停止任务")) interrupt(id);
        return runs.status(app, user, request);
    }

    /** 运行中的任务以内存为准，结束后读库。 */
    public Map<String,Object> trace(long app, long user, Long message, String request) {
        Map<String,Object> view = runs.trace(app, user, message, request);
        SiteTrace live = traces.get((String) view.get("runId"));
        if (live != null) view.put("trace", live.snapshot());
        return view;
    }

    private void interrupt(String id) {
        Thread worker = active.get(id);
        if (worker != null) worker.interrupt();
    }

    @PreDestroy
    void shutdown() {
        timer.shutdownNow();
        active.values().forEach(Thread::interrupt);
    }

    private final class Execution implements Runnable {
        final Run run;
        final AppChatGenCodeRequest req;
        final FluxSink<ServerSentEvent<String>> sink;
        final Path work;
        final long started = System.nanoTime();
        final SiteTrace trace = new SiteTrace(this::agentChanged);
        int sequence; // int stays numeric; JsonConfig serializes long values as strings
        volatile int attempt;
        volatile String stage = "ROUTE";
        String intent;
        long stageStarted = started;
        /** 阶段开始时的轮次。阶段结束时 attempt 可能已进入下一轮。 */
        int stageAttempt;

        Execution(Run run, AppChatGenCodeRequest req, FluxSink<ServerSentEvent<String>> sink) {
            this.run = run;
            this.req = req;
            this.sink = sink;
            this.work = versions.root.resolve("runs").resolve(run.id());
        }

        synchronized void send(String event, Map<String,?> payload) {
            if (sink.isCancelled()) return;
            Map<String,Object> data = new LinkedHashMap<>();
            data.put("runId", run.id());
            data.put("attempt", attempt);
            data.put("seq", ++sequence);
            data.put("stage", stage);
            data.putAll(payload);
            try {
                sink.next(ServerSentEvent.<String>builder(json.writeValueAsString(data)).event(event).build());
            } catch (JsonProcessingException e) {
                sink.error(e);
            }
        }

        void agentChanged(String agent) {
            send("agent", Map.of("agent", agent, "trace", trace.snapshot()));
        }

        /** 过程记录只供查看，写入失败不能影响建站结果。 */
        void saveTrace() {
            try {
                runs.saveTrace(run.id(), trace.snapshot().toString());
            } catch (RuntimeException e) {
                log.warn("site trace not saved run={} cause={}", run.id(), e.getClass().getSimpleName());
            }
        }

        void finish() {
            if (sink.isCancelled()) return;
            try {
                var result = runs.status(run.app(), run.user(), req.getRequestId());
                attempt = (int) result.get("attempt");
                stage = (String) result.get("stage");
                switch ((String) result.get("status")) {
                    case "SUCCEEDED" -> {
                        send("result", result);
                        send("done", Map.of());
                    }
                    case "FAILED" -> send("failed", result);
                    case "CANCELLED" -> send("cancelled", result);
                    default -> send("started", result); // duplicate in flight: reconnect via status
                }
                sink.complete();
            } catch (RuntimeException e) {
                sink.error(e);
            }
        }

        void enter(String next) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            long now = System.nanoTime();
            log.info("site run={} stage={} attempt={} elapsedMs={}", run.id(), stage, stageAttempt, (now-stageStarted)/1_000_000);
            trace.stage(stage, stageAttempt, (now-stageStarted)/1_000_000);
            stageStarted = now;
            stage = next;
            stageAttempt = attempt;
            runs.stage(run, stage, intent, attempt);
            saveTrace();
            send("stage", Map.of("trace", trace.snapshot()));
        }

        @Override
        public void run() {
            var deadline = timer.schedule(() -> {
                if (runs.stop(run.id(), false, "TIMEOUT", "任务超时，请缩小修改范围后重试")) interrupt(run.id());
            }, timeout, TimeUnit.SECONDS);
            var heartbeat = timer.scheduleAtFixedRate(() -> {
                if (!sink.isCancelled()) sink.next(ServerSentEvent.<String>builder().comment("heartbeat").build());
            }, 12, 12, TimeUnit.SECONDS);
            try (var scope = MDC.putCloseable("siteRun", run.id())) {
                send("started", Map.of());
                execute();
                try {
                    memory.invalidateCommittedSession(run.session());
                } catch (RuntimeException ex) {
                    log.warn("site cache invalidation failed run={}", run.id());
                }
            } catch (Exception e) {
                Thread.interrupted();
                String reason = switch (e) {
                    case BaseException ex -> ex.getMessage();
                    case SiteBuilder.Failure ex -> diagnosticMessage(ex);
                    case SiteModel.InvalidCode ex -> ex.getMessage();
                    case CancellationException ignored -> "任务中断";
                    case IllegalArgumentException ex when ex.getMessage() != null && ex.getMessage().contains("上下文预算")
                            -> "超出模型上下文预算，请缩小修改范围";
                    default -> "当前阶段未完成，请稍后重试";
                };
                reason = Objects.requireNonNullElse(reason, "任务失败");
                String code = e instanceof SiteBuilder.Failure failure ? failure.code() : stage + "_FAILED";
                log.warn("site run={} stage={} failure={} code={}", run.id(), stage, e.getClass().getSimpleName(), code);
                if ("COMMIT".equals(stage) && e instanceof org.springframework.dao.DataAccessException) {
                    log.warn("site run={} commit database failure", run.id(), e);
                }
                runs.stop(run.id(), false, code, reason.substring(0, Math.min(500, reason.length())));
            } finally {
                deadline.cancel(false);
                heartbeat.cancel(false);
                Thread.interrupted();
                trace.stage(stage, stageAttempt, (System.nanoTime()-stageStarted)/1_000_000);
                saveTrace();
                traces.remove(run.id());
                active.remove(run.id());
                slots.release();
                Thread.interrupted();
                try {
                    CodeVersionFiles.deleteRecursively(work);
                } catch (IOException ignored) {
                    log.warn("site cleanup deferred run={}", run.id());
                } finally {
                    finish();
                }
                log.info("site run={} stage={} attempt={} elapsedMs={} totalMs={}", run.id(), stage, attempt,
                        (System.nanoTime()-stageStarted)/1_000_000, (System.nanoTime()-started)/1_000_000);
            }
        }

        String diagnosticMessage(SiteBuilder.Failure failure) {
            try {
                var issue = json.readTree(failure.getMessage());
                String file = issue.path("file").asText();
                int line = issue.path("line").asInt();
                return (file.isBlank() ? "" : file + (line > 0 ? ":" + line : "") + " ") +
                        issue.path("message").asText("站点校验失败");
            } catch (JsonProcessingException ignored) {
                return "站点校验失败";
            }
        }

        void execute() throws IOException {
            boolean replacing = req.getReplaceImage() != null;
            String prior = replacing ? "" : runs.context(run);
            Plan plan = replacing ? new Plan("MODIFY", false, "", List.of(), List.of("图片"))
                    : model.route(req.getMessage(), run.base() != null, prior, trace);
            intent = plan.action();
            trace.intent(intent);
            trace.options(plan.options());
            String reply;
            SiteVersions.Candidate candidate = null;
            String reasoning = null;
            switch (intent) {
                case "CHAT", "CLARIFY" -> reply = plan.clarification();
                case "DEPLOY" -> {
                    enter("DEPLOY");
                    versions.require(run.app(), run.session(), Objects.requireNonNull(run.base()));
                    reply = "请预览所选版本并确认发布。";
                }
                case "GENERATE", "MODIFY" -> {
                    enter("CONTEXT");
                    var result = generate(plan, replacing);
                    reply = result.reply();
                    candidate = result.candidate();
                    reasoning = result.reasoning();
                }
                default -> throw new IllegalStateException("Unsupported action");
            }
            enter("COMMIT");
            runs.commit(run, req.getMessage(), reply, reasoning, plan.publishRequested(), candidate);
        }

        /** 并行 agent 的思考按固定顺序拼接，避免逐字交错。 */
        String joinReasoning(Map<String,StringBuffer> parts) {
            return java.util.stream.Stream.of("site", "html", "css", "js").filter(parts::containsKey)
                    .map(agent -> parts.get(agent).toString()).collect(java.util.stream.Collectors.joining("\n\n"));
        }

        /** 校验依次为 structure、build、smoke，失败项之前的都已通过。 */
        void recordChecks(SiteBuilder.Failure failure) {
            for (String check : List.of("structure", "build", "smoke")) {
                boolean failed = check.equals(failure.stage());
                trace.check(check, !failed);
                if (failed) return;
            }
        }

        record Generated(String reply, String reasoning, SiteVersions.Candidate candidate) {}

        Generated generate(Plan plan, boolean replacing) throws IOException {
            Path seed = Files.createDirectories(work.resolve("seed"));
            if ("MODIFY".equals(intent)) {
                var base = versions.require(run.app(), run.session(), Objects.requireNonNull(run.base()));
                SiteVersions.copy(versions.source(base.key()), seed);
            }
            String context = runs.context(run);
            if (req.getSelectedElement() != null) context += "\n目标元素：" + req.getSelectedElement();
            Path uploads = versions.uploads(run.type(), run.app());
            if (replacing) {
                enter("REPLACE_IMAGE");
                model.replace(uploads, seed, req.getReplaceImage());
            }
            SiteBrief brief = null;
            if (!replacing && model.usesTeam(plan, run.type())) {
                enter("PLAN");
                brief = model.brief(plan, req.getMessage(), context, trace);
            }
            String research = null;
            String researchInput = req.getMessage() + "\n" + context;
            if (!replacing && model.needsResearch(researchInput, brief)) {
                enter("RESEARCH");
                research = model.research(researchInput, brief, trace);
            }
            enter("ASSETS");
            String assets = versions.inheritCredits(run.base(), model.collect(plan, brief, uploads, seed));
            trace.assets(assets);
            String diagnostic = "";
            String retryReason = "";
            Path previous = seed;
            Set<String> failures = new HashSet<>();
            for (attempt = 1; attempt <= 3; attempt++) {
                Path dir = work.resolve(Integer.toString(attempt));
                Path src = dir.resolve("src");
                CodeVersionFiles.replaceWithTreeExceptVersions(previous, src);
                trace.attempt(attempt);
                var job = new SiteModel.Job(plan, brief, run.type(), req.getMessage(), context, research, src, assets,
                        diagnostic, Boolean.TRUE.equals(req.getReasoning()));
                if (attempt > 1) {
                    // agents 为空表示草稿整体作废，否则只清空要重做的部分。
                    var agents = model.pending(job);
                    trace.repair(attempt, retryReason, agents);
                    send("reset", Map.of("agents", agents));
                }
                try {
                    String reply = "已替换所选图片。";
                    Map<String,StringBuffer> reasoning = new ConcurrentHashMap<>();
                    if (!replacing) {
                        enter(attempt == 1 ? intent : "REPAIR");
                        int current = attempt;
                        reply = model.generate(job, new SiteModel.Output() {
                            @Override
                            public void delta(String agent, String text) {
                                if (attempt == current) send("delta", Map.of("agent", agent, "d", text));
                            }

                            @Override
                            public void thought(String agent, String text) {
                                if (attempt != current) return;
                                reasoning.computeIfAbsent(agent, key -> new StringBuffer()).append(text);
                                send("delta", Map.of("agent", agent, "r", text));
                            }
                        }, trace);
                    }
                    enter("BUILD");
                    String digest = builder.build(src, dir.resolve("dist"), () -> enter("SMOKE"));
                    List.of("structure", "build", "smoke").forEach(check -> trace.check(check, true));
                    Files.createDirectories(versions.directory(run.id()).getParent());
                    Files.move(dir, versions.directory(run.id()));
                    return new Generated(reply, joinReasoning(reasoning), new SiteVersions.Candidate(run.id(), digest, assets, attempt));
                } catch (SiteBuilder.Failure | SiteModel.InvalidCode invalid) {
                    if (invalid instanceof SiteBuilder.Failure f) recordChecks(f);
                    if (replacing || attempt >= 3 || invalid instanceof SiteBuilder.Failure f && !f.retryable()) throw invalid;
                    diagnostic = Objects.requireNonNullElse(invalid.getMessage(), "输出无效");
                    diagnostic = diagnostic.substring(0, Math.min(1000, diagnostic.length()));
                    if (!failures.add(diagnostic)) throw invalid;
                    previous = src;
                    retryReason = invalid instanceof SiteBuilder.Failure f ? diagnosticMessage(f) : diagnostic;
                    send("retry", Map.of("reason", retryReason));
                } catch (RuntimeException failure) {
                    // A transport retry consumes an attempt but carries no new model diagnosis.
                    Throwable cause = failure;
                    while (cause.getCause() != null && cause != cause.getCause()) cause = cause.getCause();
                    if (attempt >= 3 || replacing || "BUILD".equals(stage) || "SMOKE".equals(stage)
                            || !(cause instanceof ConnectException || cause instanceof SocketTimeoutException
                            || cause instanceof TimeoutException)) throw failure;
                    // 分工时已写完的文件都是完整的，下一轮只补缺的。
                    previous = src;
                    retryReason = "模型服务暂不可用";
                    send("retry", Map.of("reason", retryReason));
                    try {
                        TimeUnit.MILLISECONDS.sleep(300L << (attempt - 1));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new CancellationException();
                    }
                }
            }
            throw new IllegalStateException("Repair budget exhausted");
        }
    }
}
