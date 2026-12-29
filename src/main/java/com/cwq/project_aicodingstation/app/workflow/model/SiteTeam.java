package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.ai.enums.CodeGenTypeEnum;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.InvalidCode;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.Job;
import com.cwq.project_aicodingstation.app.workflow.model.SiteModel.Output;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.jsoup.Jsoup;
import org.slf4j.MDC;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** 多文件新建：主 agent 定约定，HTML 先完成，CSS 和 JS 再并行。每个子 agent 只写自己的文件，写完即保留。 */
@Slf4j
final class SiteTeam {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, String> FILES = new LinkedHashMap<>();
    private static final String MISSING_IDS = "缺少约定的 ID";

    static {
        FILES.put("html", "index.html");
        FILES.put("css", "style.css");
        FILES.put("js", "script.js");
    }

    private final AgentClient client;
    private final SiteGenerator generator;

    SiteTeam(AgentClient client, SiteGenerator generator) {
        this.client = client;
        this.generator = generator;
    }

    /** 方案无效、超时或服务出错时返回 null，由调用方退回单次生成。 */
    SiteBrief plan(String message, String context, boolean allowImages, SiteTrace trace) {
        try {
            var brief = trace.agent("lead", span -> {
                var input = JSON.createObjectNode().put("message", message).put("context", context)
                        .put("imagesAllowed", allowImages);
                return SiteBrief.parse(client.json(span, prompt("plan"), input.toString()), allowImages);
            });
            trace.brief(brief);
            return brief;
        } catch (CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("site run={} team plan fallback: {}", MDC.get("siteRun"), e.getClass().getSimpleName());
            trace.fallback("页面方案未通过，改用单次生成：" + SiteTrace.describe(e));
            return null;
        }
    }

    /** 本轮要重做的子 agent：缺的文件加上被诊断指出的文件。为空表示只能整体修复。 */
    static List<String> pending(Path src, String diagnostic) {
        String blamed = blamedFile(diagnostic);
        return FILES.keySet().stream().filter(agent -> FILES.get(agent).equals(blamed)
                || !Files.isRegularFile(CandidateFiles.resolve(src, FILES.get(agent)))).toList();
    }

    private static String blamedFile(String diagnostic) {
        if (diagnostic.startsWith("{")) {
            try {
                return JSON.readTree(diagnostic).path("file").asText("");
            } catch (JsonProcessingException e) {
                return "";
            }
        }
        return FILES.values().stream().filter(file -> diagnostic.startsWith(file + "：")).findFirst().orElse("");
    }

    String generate(Job job, Output output, SiteTrace trace) {
        List<String> agents = pending(job.src(), job.diagnostic());
        if (agents.isEmpty()) {
            trace.agent("site", span -> generator.generate(job, output, span));
            return reply(job);
        }
        if (agents.contains("html")) write("html", job, output, trace);
        parallel(agents.stream().filter(agent -> !"html".equals(agent))
                .<Runnable>map(agent -> () -> write(agent, job, output, trace)).toList());
        SiteAssets.credit(job.src(), job.assets());
        return reply(job);
    }

    private void write(String agent, Job job, Output output, SiteTrace trace) {
        String file = FILES.get(agent);
        trace.agent(agent, span -> {
            String body = client.code(span, prompt(agent), input(agent, job), job.thinking(),
                    text -> output.delta(agent, text), text -> output.thought(agent, text));
            String code;
            try {
                var changes = generator.parse(CodeGenTypeEnum.MULTI_FILE, body);
                if (!changes.keySet().equals(java.util.Set.of(file))) throw new InvalidCode("只能输出一个完整的代码块");
                code = changes.get(file);
                if ("html".equals(agent)) checkHtml(code, job);
            } catch (InvalidCode e) {
                throw new InvalidCode(file + "：" + e.getMessage());
            }
            CandidateFiles.write(job.src(), file, code.getBytes(StandardCharsets.UTF_8));
            return null;
        });
    }

    private static void checkHtml(String code, Job job) {
        var document = Jsoup.parse(code);
        if (document.select("link[rel=stylesheet][href~=^(\\./)?style\\.css$]").isEmpty()
                || document.select("script[src~=^(\\./)?script\\.js$]").isEmpty()) {
            throw new InvalidCode("必须引用同目录的样式表和脚本文件");
        }
        var missing = job.brief().ids().stream().filter(id -> document.getElementById(id) == null).toList();
        // 只为此返工一次。CSS 和 JS 会读到真实的 HTML，再次缺少时仍可继续。
        if (!missing.isEmpty() && !job.diagnostic().contains(MISSING_IDS)) {
            throw new InvalidCode(MISSING_IDS + " " + String.join("、", missing));
        }
    }

    private String input(String agent, Job job) {
        try {
            var data = JSON.createObjectNode().put("message", job.message()).put("context", job.context());
            data.set("brief", JSON.valueToTree(job.brief()));
            if ("html".equals(agent)) data.set("requiredIds", JSON.valueToTree(job.brief().ids()));
            if (!"js".equals(agent)) data.set("assets", JSON.readTree(job.assets()));
            if ("html".equals(agent) && job.research() != null) data.set("research", JSON.readTree(job.research()));
            var sources = data.putObject("sources");
            for (String file : FILES.values()) {
                Path path = CandidateFiles.resolve(job.src(), file);
                boolean needed = file.equals(FILES.get(agent)) || "index.html".equals(file) || job.diagnostic().startsWith("{");
                if (needed && Files.isRegularFile(path)) sources.put(file, Files.readString(path));
            }
            // 另一个文件的问题与本 agent 无关，传过去只会误导。
            boolean mine = FILES.get(agent).equals(blamedFile(job.diagnostic()));
            data.put("diagnostic", mine ? job.diagnostic() : "");
            return JSON.writeValueAsString(data);
        } catch (IOException e) {
            throw new UncheckedIOException("读取模型输入失败", e);
        }
    }

    /** 各子任务互不取消：一个失败时让另一个写完，修复时就不必重做。只有整个任务停止才中断它们。 */
    private static void parallel(List<Runnable> tasks) {
        var trace = MDC.getCopyOfContextMap();
        var failures = new ArrayList<RuntimeException>();
        var threads = tasks.stream().map(task -> Thread.ofVirtual().name("site-agent").start(() -> {
            if (trace != null) MDC.setContextMap(trace);
            try {
                task.run();
            } catch (RuntimeException e) {
                synchronized (failures) {
                    failures.add(e);
                }
            } finally {
                MDC.clear();
            }
        })).toList();
        boolean interrupted = false;
        for (Thread thread : threads) {
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException e) {
                    // 候选目录随后会被删除，必须等子任务真正退出。
                    interrupted = true;
                    threads.forEach(Thread::interrupt);
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("已取消建站任务");
        }
        if (failures.isEmpty()) return;
        throw failures.stream().filter(InvalidCode.class::isInstance).findFirst().orElse(failures.getFirst());
    }

    private static String reply(Job job) {
        var text = new StringBuilder(job.brief().summary()).append('\n');
        FILES.forEach((agent, file) -> {
            try {
                text.append('\n').append(file).append("\n```").append("js".equals(agent) ? "javascript" : agent).append('\n')
                        .append(Files.readString(CandidateFiles.resolve(job.src(), file)).strip()).append("\n```\n");
            } catch (IOException e) {
                throw new UncheckedIOException("读取候选文件失败", e);
            }
        });
        return text.toString();
    }

    private static String prompt(String name) {
        try {
            return new ClassPathResource("prompt/codegen/team-" + name + ".txt").getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("读取提示词失败", e);
        }
    }
}
