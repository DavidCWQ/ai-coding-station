package com.cwq.project_aicodingstation.app.workflow.model;

import com.cwq.project_aicodingstation.ai.enums.CodeGenTypeEnum;
import com.cwq.project_aicodingstation.app.dto.AppReplaceImageRequest;
import com.cwq.project_aicodingstation.core.parser.CodeParserExecutor;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CancellationException;

/** 无会话状态。调用方负责选择基线、隔离候选目录和提交已通过校验的版本。 */
@Service
public class SiteModel {
    public record Plan(String action, boolean publishRequested, String clarification,
                       List<String> assetNeeds, List<String> changeScope, List<String> options) {
        public Plan {
            assetNeeds = List.copyOf(assetNeeds);
            changeScope = List.copyOf(changeScope);
            options = options == null ? List.of() : List.copyOf(options);
        }

        public Plan(String action, boolean publishRequested, String clarification,
                    List<String> assetNeeds, List<String> changeScope) {
            this(action, publishRequested, clarification, assetNeeds, changeScope, List.of());
        }
    }

    /** 一轮代码生成的输入。brief 为空时单次生成；research 为空表示本次没有查资料。 */
    public record Job(Plan plan, SiteBrief brief, String type, String message, String context, String research,
                      Path src, String assets, String diagnostic, boolean thinking) {}

    /** agent 为 site、html、css 或 js。css 和 js 会从不同线程同时回调。 */
    public interface Output {
        void delta(String agent, String text);

        void thought(String agent, String text);
    }

    /** 只有模型输出错误可回传模型修正；取消、预算、磁盘或服务故障不属于此类。 */
    public static class InvalidCode extends RuntimeException {
        public InvalidCode(String message) {
            super(message);
        }
    }

    private final IntentRouter router;
    private final SiteAssets assets;
    private final SiteSearch search;
    private final AgentClient client;
    private final SiteGenerator generator;
    private final SiteTeam team;
    private final boolean multiAgent;

    public SiteModel(ChatModel myChatModel, StreamingChatModel myStreamingChatModel,
                     CodeParserExecutor parser, SiteAssets assets, SiteSearch search,
                     @Value("${site.multi-agent-enabled:true}") boolean multiAgent,
                     @Value("${SITE_MODEL_INPUT_CHARS:100000}") int inputChars,
                     @Value("${SITE_MODEL_OUTPUT_TOKENS:65536}") int outputTokens,
                     @Value("${SITE_MODEL_TIMEOUT_SECONDS:300}") int timeoutSeconds) {
        this.router = new IntentRouter(myChatModel);
        this.assets = assets;
        this.search = search;
        this.multiAgent = multiAgent;
        this.client = new AgentClient(myStreamingChatModel, inputChars, outputTokens, timeoutSeconds);
        this.generator = new SiteGenerator(client, parser);
        this.team = new SiteTeam(client, generator);
    }

    public Plan route(String message, boolean hasBase, SiteTrace trace) {
        return route(message, hasBase, "", trace);
    }

    public Plan route(String message, boolean hasBase, String context, SiteTrace trace) {
        checkCancelled();
        return router.route(message, hasBase, context, trace);
    }

    /** 只有多文件新建需要分工；局部修改改动小，单次生成更快也更稳。 */
    public boolean usesTeam(Plan plan, String type) {
        return multiAgent && "GENERATE".equals(plan.action()) && CodeGenTypeEnum.getEnumByValue(type) == CodeGenTypeEnum.MULTI_FILE;
    }

    /** 返回 null 表示方案不可用，应退回单次生成。 */
    public SiteBrief brief(Plan plan, String message, String context, SiteTrace trace) {
        checkCancelled();
        return team.plan(message, context, !plan.assetNeeds().isEmpty(), trace);
    }

    public boolean needsResearch(String message, SiteBrief brief) {
        return search.wanted(message, brief == null ? List.of() : brief.queries());
    }

    public String research(String message, SiteBrief brief, SiteTrace trace) {
        checkCancelled();
        return search.research(client, message, brief == null ? List.of() : brief.queries(), trace);
    }

    public String collect(Plan plan, SiteBrief brief, Path uploadsRoot, Path src) {
        checkCancelled();
        return assets.collect(plan.assetNeeds(), brief == null ? List.of() : brief.images(), uploadsRoot, src);
    }

    /** 本轮要重做的子 agent；为空表示重新输出整体内容。 */
    public List<String> pending(Job job) {
        return job.brief() == null ? List.of() : SiteTeam.pending(job.src(), job.diagnostic());
    }

    public String generate(Job job, Output output, SiteTrace trace) {
        checkCancelled();
        return job.brief() != null ? team.generate(job, output, trace)
                : trace.agent("site", span -> generator.generate(job, output, span));
    }

    public void replace(Path uploadsRoot, Path src, AppReplaceImageRequest request) {
        checkCancelled();
        assets.replace(uploadsRoot, src, request);
    }

    static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("已取消建站任务");
        }
    }
}
