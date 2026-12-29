package com.cwq.project_aicodingstation.app.controller;

import com.cwq.project_aicodingstation.app.dto.AppAddRequest;
import com.cwq.project_aicodingstation.app.dto.AppChatGenCodeRequest;
import com.cwq.project_aicodingstation.app.dto.AppCodeVersionListRequest;
import com.cwq.project_aicodingstation.app.dto.AppCodeVersionRequest;
import com.cwq.project_aicodingstation.app.dto.AppDeployRequest;
import com.cwq.project_aicodingstation.app.dto.AppQueryRequest;
import com.cwq.project_aicodingstation.app.dto.AppUpdateRequest;
import com.cwq.project_aicodingstation.app.version.CodeVersionService;
import com.cwq.project_aicodingstation.app.workflow.SiteAccess;
import com.cwq.project_aicodingstation.app.workflow.SiteWorkflowOrchestrator;
import com.cwq.project_aicodingstation.app.workflow.SiteReleaseService;
import com.cwq.project_aicodingstation.app.workflow.SiteVersions;
import com.cwq.project_aicodingstation.app.config.AppDeployConfig;
import com.cwq.project_aicodingstation.app.entity.App;
import com.cwq.project_aicodingstation.app.service.AppService;
import com.cwq.project_aicodingstation.app.vo.AppVO;
import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.request.DeleteRequest;
import com.cwq.project_aicodingstation.common.response.BaseResponse;
import com.cwq.project_aicodingstation.common.utils.BusinessAssert;
import com.cwq.project_aicodingstation.common.utils.ResultUtils;
import com.cwq.project_aicodingstation.ai.utils.SSEStreamUtils;
import com.cwq.project_aicodingstation.core.download.ProjectDownloadService;
import com.cwq.project_aicodingstation.user.service.UserService;
import com.cwq.project_aicodingstation.user.vo.UserLoginVO;
import com.mybatisflex.core.paginate.Page;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.io.File;
import java.util.List;

/**
 * @apiNote App Control Layer (普通用户)
 * [调用链：Controller → Service (业务规则、Assert) → Mapper → DataBase；按业务域分包，按业务模块纵向拆]
 * Controller 只做「参数接收 + 转发」
 * @author <a href="https://github.com/DavidCWQ">DavidCWQ</a>
 */

@RestController
@RequestMapping("/app")
public class AppController {

    @Resource
    private AppService appService;

    @Resource
    private UserService userService;

    @Resource
    private AppDeployConfig appDeployConfig;

    @Resource
    private ProjectDownloadService projectDownloadService;

    @Resource
    private CodeVersionService codeVersionService;

    @Resource
    private SiteWorkflowOrchestrator workflow;
    @Resource
    private SiteAccess siteAccess;
    @Resource
    private SiteVersions siteVersions;
    @Resource
    private SiteReleaseService releases;

    /* ======================= 用户接口 ======================= */

    /**
     * 用户创建应用
     */
    @PostMapping("/create")
    public BaseResponse<Long> createApp(@RequestBody AppAddRequest req,
                                        HttpServletRequest request) {
        return ResultUtils.success(
                appService.createApp(req, userService.getUserLoginVO(request))
        );
    }

    /**
     * 用户更新应用
     */
    @PostMapping("/update")
    public BaseResponse<Boolean> updateApp(@RequestBody AppUpdateRequest req,
                                           HttpServletRequest request) {
        return ResultUtils.success(
                appService.updateApp(req, userService.getUserLoginVO(request))
        );
    }

    /**
     * 用户删除应用
     */
    @PostMapping("/delete")
    public BaseResponse<Boolean> deleteApp(@RequestBody DeleteRequest req,
                                           HttpServletRequest request) {
        return ResultUtils.success(
                appService.deleteApp(req, userService.getUserLoginVO(request))
        );
    }

    /**
     * 根据 id 获取应用详情
     */
    @GetMapping("/get/{id}")
    public BaseResponse<AppVO> getApp(@PathVariable Long id) {
        return ResultUtils.success(appService.getAppVOById(id));
    }

    /**
     * 分页获取 当前用户创建的应用列表
     */
    @PostMapping("/my/list")
    public BaseResponse<Page<AppVO>> listMyApps(@RequestBody AppQueryRequest req,
                                                HttpServletRequest request) {
        return ResultUtils.success(
                appService.listMyApps(req, userService.getUserLoginVO(request))
        );
    }

    /**
     * 分页获取 精选应用列表
     */
    @PostMapping("/featured/list")
    public BaseResponse<Page<AppVO>> listFeaturedApps(@RequestBody AppQueryRequest req) {
        return ResultUtils.success(appService.listFeaturedApps(req));
    }

    /* ======================= SSE接口 ======================= */

    /**
     * 应用聊天生成代码 (SSE流式)
     */
    @GetMapping(value = "/chat/genCode", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> chatToGenCode(@RequestParam Long appId,
                                                       @RequestParam Long sessionId,
                                                       @RequestParam String message,
                                                       HttpServletRequest request) {
        siteAccess.requireLegacy(appId);
        return SSEStreamUtils.toJsonDataSSE(appService
                .chatToGenCode(appId, sessionId, message, userService.getUserLoginVO(request))
        );
    }

    /**
     * 应用聊天生成代码 (SSE流式，POST 防止长文本触发 431 ERROR)
     */
    @PostMapping(value = "/chat/genCode", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> chatToGenCode(@RequestBody @Valid AppChatGenCodeRequest req,
                                                       HttpServletRequest request) {
        if (Integer.valueOf(2).equals(req.getProtocolVersion())) {
            return workflow.stream(req, userService.getUserLoginVO(request));
        }
        siteAccess.requireLegacy(req.getAppId());
        return SSEStreamUtils.toJsonDataSSE(appService
                .chatToGenCode(req.getAppId(), req.getSessionId(), req.getMessage(),
                        userService.getUserLoginVO(request), Boolean.TRUE.equals(req.getReasoning()))
        );
    }

    /**
     * 列出会话里可预览的版本。缺的快照会在这次请求里补上。
     */
    @PostMapping("/code/version/list")
    public BaseResponse<List<Long>> listCodeVersions(@RequestBody @Valid AppCodeVersionListRequest req,
                                                     HttpServletRequest request) {
        siteAccess.requireLegacy(req.getAppId());
        return ResultUtils.success(codeVersionService.listVersions(
                req.getAppId(), req.getSessionId(), userService.getUserLoginVO(request)));
    }

    /**
     * 把刚写完的工作目录固定成这一条消息的版本。
     */
    @PostMapping("/code/version/pin")
    public BaseResponse<Boolean> pinCodeVersion(@RequestBody @Valid AppCodeVersionRequest req,
                                                HttpServletRequest request) {
        siteAccess.requireLegacy(req.getAppId());
        codeVersionService.pin(req.getAppId(), req.getSessionId(), req.getMessageId(),
                userService.getUserLoginVO(request));
        return ResultUtils.success(true);
    }

    /**
     * 从当前显示的版本继续改，并丢掉它之后的对话。
     */
    @PostMapping("/code/version/continue")
    public BaseResponse<Boolean> continueCodeVersion(@RequestBody @Valid AppCodeVersionRequest req,
                                                     HttpServletRequest request) {
        siteAccess.requireLegacy(req.getAppId());
        codeVersionService.continueFrom(req.getAppId(), req.getSessionId(), req.getMessageId(),
                userService.getUserLoginVO(request));
        return ResultUtils.success(true);
    }

    /**
     * 应用部署
     */
    @PostMapping("/deploy")
    public BaseResponse<String> deployApp(@RequestBody AppDeployRequest req,
                                          HttpServletRequest request) {
        BusinessAssert.notNull(req.getAppId(), ErrorCode.PARAMS_MISSING, "应用 ID 不能为空");
        if (siteAccess.managed(req.getAppId()) || req.getConfirmationId() != null) {
            siteAccess.requireWritable(req.getAppId());
            return ResultUtils.success(releases.confirm(req, userService.getUserLoginVO(request)));
        }
        return ResultUtils.success(
                appService.deployApp(req, userService.getUserLoginVO(request))
        );
    }

    /**
     * 下载应用生成代码 (ZIP)
     *
     * @param appId    应用 ID
     * @param request  请求
     * @param response 响应
     */
    @GetMapping("/download/{appId}")
    public void downloadAppCode(@PathVariable Long appId,
                                @RequestParam(value = "messageId", required = false) Long messageId,
                                HttpServletRequest request,
                                HttpServletResponse response) {

        // 1. 参数校验
        BusinessAssert.requireTrue(appId != null && appId > 0,
                ErrorCode.PARAMS_ERROR, "应用ID无效");

        App app = appService.getById(appId);
        BusinessAssert.notNull(app, ErrorCode.NOT_FOUND, "应用不存在");

        UserLoginVO userVO = userService.getUserLoginVO(request);
        BusinessAssert.equals(app.getUserId(), userVO.getId(),
                ErrorCode.NO_PERMISSION, "无权限下载该应用代码：仅原作者可下载");

        String sourceDirName = app.getCodeGenType() + "_" + appId;
        String sourceDirPath = appDeployConfig.getOutputDir() + File.separator + sourceDirName;
        File sourceDir = siteAccess.managed(appId) ? siteVersions.download(appId, messageId).toFile()
                : messageId == null
                ? new File(sourceDirPath)
                : codeVersionService.requireSnapshot(app, messageId).toFile();
        BusinessAssert.requireTrue(sourceDir.exists() && sourceDir.isDirectory(),
                ErrorCode.NOT_FOUND, "应用代码不存在，请先生成代码");

        String downloadFileName = String.valueOf(appId);
        projectDownloadService.downloadProjectAsZip(sourceDir.getAbsolutePath(), downloadFileName, response);
    }
}
