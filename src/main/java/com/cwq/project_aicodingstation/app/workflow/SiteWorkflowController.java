package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.app.dto.AppDeployRequest;
import com.cwq.project_aicodingstation.common.auth.ResourceAuthHelper;
import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BaseException;
import com.cwq.project_aicodingstation.common.response.BaseResponse;
import com.cwq.project_aicodingstation.common.utils.BusinessAssert;
import com.cwq.project_aicodingstation.common.utils.ResultUtils;
import com.cwq.project_aicodingstation.user.service.UserService;
import com.cwq.project_aicodingstation.user.vo.UserLoginVO;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@RestController
@RequestMapping("/app")
@RequiredArgsConstructor
public class SiteWorkflowController {
    private final SiteAccess access;
    private final SiteVersions versions;
    private final SiteRuns runs;
    private final SiteWorkflowOrchestrator workflow;
    private final SiteReleaseService releases;
    private final UserService users;
    private final ResourceAuthHelper auth;

    @GetMapping("/workflow/info")
    public BaseResponse<Map<String,Object>> info(@RequestParam long appId, @RequestParam long sessionId,
                                                HttpServletRequest request) {
        UserLoginVO user = null;
        try {
            user = users.getUserLoginVO(request);
        } catch (BaseException e) {
            if (e.getCode() != ErrorCode.NOT_LOGIN.getCode()) throw e;
        }
        var app = auth.requireAppReadable(appId, user);
        Map<String,Object> info = new LinkedHashMap<>();
        boolean enabled = access.managed(appId);
        info.put("enabled", enabled);
        if (enabled) {
            boolean owner = user != null && Objects.equals(app.getUserId(), user.getId());
            var sessions = access.db.queryForList("""
                    select id from chat_session where app_id=? and id=? and user_id=? and is_deleted=0
                    """, appId, sessionId, app.getUserId());
            BusinessAssert.requireTrue(!sessions.isEmpty(), ErrorCode.NOT_FOUND, "会话不存在");
            info.put("readOnly", !owner || !access.writable(appId));
            info.put("versions", versions.list(appId, sessionId));
            access.db.query("""
                    select r.message_id,r.deploy_key from site_state s join site_release r on s.release_id=r.id
                    where s.app_id=? and r.app_id=s.app_id and r.confirmed_at is not null
                    """, rs -> {
                info.put("publishedMessageId", rs.getString(1));
                info.put("deployUrl", releases.deployUrl(rs.getString(2)));
            }, appId);
        }
        return ResultUtils.success(info);
    }

    @GetMapping("/workflow/status")
    public BaseResponse<Map<String,Object>> status(@RequestParam long appId, @RequestParam String requestId,
                                                  HttpServletRequest request) {
        return ResultUtils.success(runs.status(appId, users.getUserLoginVO(request).getId(), requestId));
    }

    /** messageId 查看某个版本，requestId 查看某次任务（含失败和已停止），二选一。 */
    @GetMapping("/workflow/trace")
    public BaseResponse<Map<String,Object>> trace(@RequestParam long appId, @RequestParam(required = false) Long messageId,
                                                 @RequestParam(required = false) String requestId, HttpServletRequest request) {
        return ResultUtils.success(workflow.trace(appId, users.getUserLoginVO(request).getId(), messageId, requestId));
    }

    public record Cancel(long appId, String requestId) {}

    @PostMapping("/workflow/cancel")
    public BaseResponse<Map<String,Object>> cancel(@RequestBody Cancel cancel, HttpServletRequest request) {
        return ResultUtils.success(workflow.cancel(cancel.appId(), users.getUserLoginVO(request).getId(), cancel.requestId()));
    }

    @PostMapping("/deploy/prepare")
    public BaseResponse<Map<String,Object>> prepare(@RequestBody @Valid AppDeployRequest req, HttpServletRequest request) {
        var user = users.getUserLoginVO(request);
        access.requireWritable(req.getAppId());
        return ResultUtils.success(releases.prepare(req, user));
    }
}
