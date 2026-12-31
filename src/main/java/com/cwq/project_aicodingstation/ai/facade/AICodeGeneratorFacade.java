/*
 * 门面模式[设计模式]
 * 门面模式通过提供一个统一的高层接口来隐藏子系统的复杂性，؜؜؜
 * 让客户端只需要与这个简化的接口交互，而不用了解内部的复杂实现细节。
 * */

package com.cwq.project_aicodingstation.ai.facade;

import cn.hutool.core.util.StrUtil;
import com.cwq.project_aicodingstation.ai.AICodeGeneratorService;
import com.cwq.project_aicodingstation.ai.AICodeGeneratorServiceFactory;
import com.cwq.project_aicodingstation.ai.enums.CodeGenTypeEnum;
import com.cwq.project_aicodingstation.ai.memory.ChatMemorySummarizer;
import com.cwq.project_aicodingstation.ai.model.StreamChunk;
import com.cwq.project_aicodingstation.ai.result.HtmlFileCodeResult;
import com.cwq.project_aicodingstation.ai.result.MultiFileCodeResult;
import com.cwq.project_aicodingstation.ai.utils.TokenStreamSupport;
import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.utils.BusinessAssert;
import com.cwq.project_aicodingstation.core.parser.CodeParserExecutor;
import com.cwq.project_aicodingstation.core.saver.CodeFileSaverExecutor;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.File;

/**
 * AI 代码生成外观类，组合生成和保存功能
 */
@Service
@Slf4j
public class AICodeGeneratorFacade {

    @Resource
    private AICodeGeneratorServiceFactory aiCodeGeneratorServiceFactory;

    @Resource
    private ChatMemorySummarizer chatMemorySummarizer;

    @Resource
    private CodeFileSaverExecutor codeFileSaver;

    @Resource
    private CodeParserExecutor codeParser;

    /**
     * 统一入口：根据类型生成并保存代码
     *
     * @param userMessage     用户提示词
     * @param codeGenTypeEnum 生成类型
     * @return 保存的目录
     */
    public File generateAndSaveCode(String userMessage, CodeGenTypeEnum codeGenTypeEnum,
                                    Long appId, Long sessionId) {
        BusinessAssert.notNull(codeGenTypeEnum, ErrorCode.SYSTEM_ERROR, "生成类型为空");
        AICodeGeneratorService aiCodeGeneratorService =
                aiCodeGeneratorServiceFactory.getAICodeGeneratorService(sessionId);
        return codeFileSaver.executeSaver(
                aiCodeGeneratorService.generateCode(withMemory(sessionId, userMessage), codeGenTypeEnum),
                codeGenTypeEnum, appId
        );
    }

    /**
     * 通用流式代码处理方法
     *
     * @param codeStream  代码流
     * @param codeGenType 代码生成类型
     * @return 流式响应
     */
    private Flux<StreamChunk> processCodeStream(Flux<StreamChunk> codeStream, CodeGenTypeEnum codeGenType, Long appId) {
        // Legacy only. Saving is part of the stream, so a failed write cannot emit a successful done.
        return Flux.defer(() -> {
            StringBuilder builder = new StringBuilder();
            Mono<StreamChunk> save = Mono.<StreamChunk>fromRunnable(() -> {
                Object parsed = codeParser.executeParser(builder.toString(), codeGenType);
                if (hasSavableCode(parsed)) codeFileSaver.executeSaver(parsed, codeGenType, appId);
            }).subscribeOn(Schedulers.boundedElastic());
            return codeStream.doOnNext(chunk -> {
                if (!chunk.reasoning()) builder.append(chunk.text());
            }).concatWith(save);
        });
    }

    /**
     * 统一入口：根据类型生成并保存代码（流式）
     *
     * @param userMessage   用户提示词
     * @param codeGenType   生成类型
     * @return 生成的代码（流式）
     */
    public Flux<StreamChunk> generateAndSaveCodeStream(String userMessage, CodeGenTypeEnum codeGenType,
                                                       Long appId, Long sessionId) {
        return generateAndSaveCodeStream(userMessage, codeGenType, appId, sessionId, false);
    }

    public Flux<StreamChunk> generateAndSaveCodeStream(String userMessage, CodeGenTypeEnum codeGenType,
                                                       Long appId, Long sessionId, boolean reasoning) {
        BusinessAssert.notNull(codeGenType, ErrorCode.SYSTEM_ERROR, "生成类型为空");
        AICodeGeneratorService aiCodeGeneratorService =
                aiCodeGeneratorServiceFactory.getAICodeGeneratorService(sessionId, reasoning);
        return processCodeStream(
                TokenStreamSupport.flux(aiCodeGeneratorService.generateCodeStream(withMemory(sessionId, userMessage), codeGenType)),
                codeGenType, appId
        );
    }

    private String withMemory(Long sessionId, String userMessage) {
        return chatMemorySummarizer.withMemory(userMessage, chatMemorySummarizer.recallApp(sessionId));
    }

    private static boolean hasSavableCode(Object parsed) {
        if (parsed instanceof HtmlFileCodeResult html) {
            return StrUtil.isNotBlank(html.getHtmlCode());
        }
        if (parsed instanceof MultiFileCodeResult multi) {
            return StrUtil.isNotBlank(multi.getHtmlCode())
                    || StrUtil.isNotBlank(multi.getCssCode())
                    || StrUtil.isNotBlank(multi.getJsCode());
        }
        return false;
    }

}
