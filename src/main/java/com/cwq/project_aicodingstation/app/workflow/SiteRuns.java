package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.ai.memory.ChatMemorySummarizer;
import com.cwq.project_aicodingstation.app.dto.AppChatGenCodeRequest;
import com.cwq.project_aicodingstation.chat.service.ChatHistoryService;
import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import com.cwq.project_aicodingstation.common.utils.BusinessAssert;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.CancellationException;

@Service
public class SiteRuns {
    record Run(String id, long app, long session, long user, String type, Long base, Long expectedHead, boolean fresh) {}

    private final SiteAccess access;
    private final JdbcTemplate db;
    private final ChatHistoryService history;
    private final SiteVersions versions;
    private final ChatMemorySummarizer summaries;

    public SiteRuns(SiteAccess access, ChatHistoryService history, SiteVersions versions,
                    ChatMemorySummarizer summaries) {
        this.access = access;
        this.db = access.db;
        this.history = history;
        this.versions = versions;
        this.summaries = summaries;
    }

    // Lock only for claiming the request. Never hold a DB transaction across a model or browser call.
    @Transactional
    public Run begin(AppChatGenCodeRequest req, long user, String hash) {
        long app = req.getAppId(), session = req.getSessionId();
        access.requireWritable(app);
        String type = access.owner(app, session, user, true);
        var existing = db.query("""
                select run_id,request_hash,base_id,expected_edit_id from site_run
                where user_id=? and app_id=? and request_id=? for update
                """, (rs, i) -> {
            BusinessAssert.equals(hash, rs.getString(2), ErrorCode.DATA_CONFLICT, "请求 ID 已用于其他内容");
            return new Run(rs.getString(1), app, session, user, type, rs.getObject(3, Long.class),
                    rs.getObject(4, Long.class), false);
        }, user, app, req.getRequestId());
        if (!existing.isEmpty()) return existing.getFirst();
        if (req.getRetryOf() != null && summaries != null) summaries.invalidateApp(session);
        access.activate(app);
        Long expected = db.queryForObject("select edit_id from site_state where app_id=? for update", Long.class, app);
        Long base = req.getBaseMessageId();
        if (req.getRetryOf() != null) {
            var previous = db.queryForList("""
                    select base_id from site_run where user_message_id=? and session_id=? and app_id=? and user_id=?
                    """, Long.class, req.getRetryOf(), session, app, user);
            if (previous.isEmpty()) {
                // Legacy turns are linear. Only a snapshot predating the original prompt can be its base.
                var anchor = db.queryForList("""
                        select id,create_time from chat_history where id=? and app_id=? and session_id=? and user_id=?
                        and message_type='user' and is_deleted=0
                        """, req.getRetryOf(), app, session, user);
                BusinessAssert.requireTrue(!anchor.isEmpty(), ErrorCode.NOT_FOUND, "原消息不存在");
                Object time = anchor.getFirst().get("create_time");
                var prior = db.queryForList("""
                        select id from chat_history where app_id=? and session_id=? and user_id=? and is_deleted=0
                        and message_type='ai' and (create_time<? or (create_time=? and id<?))
                        order by create_time desc,id desc
                        """, Long.class, app, session, user, time, time, req.getRetryOf());
                base = prior.stream().filter(id -> versions.hasSnapshot(type, app, id)).findFirst().orElse(null);
            } else {
                base = previous.getFirst();
            }
        } else if (base == null) {
            var latest = db.queryForList("""
                    select v.message_id from site_version v join chat_history h on v.message_id=h.id
                    where v.app_id=? and v.session_id=? and h.is_deleted=0 order by h.create_time desc,h.id desc limit 1
                    """, Long.class, app, session);
            if (!latest.isEmpty()) base = latest.getFirst();
        }
        var image = req.getReplaceImage();
        if (image != null) {
            BusinessAssert.requireTrue(base != null && base.equals(image.getMessageId()) && image.getAppId().equals(app),
                    ErrorCode.PARAMS_ERROR, "请选择换图版本");
        }
        if (base != null) {
            var allowed = db.queryForList("""
                    select id from chat_history where id=? and session_id=? and app_id=? and user_id=?
                    and message_type='ai' and is_deleted=0
                    """, base, session, app, user);
            BusinessAssert.requireTrue(!allowed.isEmpty(), ErrorCode.NO_PERMISSION, "版本不属于当前会话");
        }
        String id = UUID.randomUUID().toString();
        db.update("""
                insert into site_run(run_id,app_id,session_id,user_id,request_id,request_hash,base_id,expected_edit_id,stage,status)
                values(?,?,?,?,?,?,?,?,'ROUTE','RUNNING')
                """, id, app, session, user, req.getRequestId(), hash, base, expected);
        return new Run(id, app, session, user, type, base, expected, true);
    }

    public Map<String,Object> status(long app, long user, String request) {
        var rows = db.query("""
                select r.*,h.message,v.storage_key from site_run r
                join app a on a.id=r.app_id and a.is_deleted=0 and a.user_id=r.user_id
                join chat_session s on s.id=r.session_id and s.is_deleted=0 and s.user_id=r.user_id
                left join chat_history h on h.id=r.message_id and h.is_deleted=0
                left join site_version v on v.run_id=r.run_id
                where r.app_id=? and r.user_id=? and r.request_id=?
                """, (rs, i) -> {
            Map<String,Object> result = new LinkedHashMap<>();
            result.put("runId", rs.getString("run_id"));
            result.put("status", rs.getString("status"));
            result.put("stage", rs.getString("stage"));
            result.put("attempt", rs.getInt("attempt"));
            result.put("error", rs.getString("failure"));
            result.put("errorCode", rs.getString("error_code"));
            result.put("baseMessageId", rs.getString("base_id"));
            result.put("userMessageId", rs.getString("user_message_id"));
            result.put("messageId", rs.getString("message_id"));
            result.put("content", rs.getString("message"));
            String key = rs.getString("storage_key");
            if (key != null) result.put("previewUrl", versions.preview(key));
            if ("SUCCEEDED".equals(rs.getString("status")) && rs.getBoolean("publish_requested")) {
                result.put("publishRequested", true);
                result.put("deployMessageId", rs.getString(key == null ? "base_id" : "message_id"));
            }
            var options = storedOptions(rs.getString("run_id"));
            if (!options.isEmpty()) result.put("options", options);
            result.values().removeIf(Objects::isNull);
            return result;
        }, app, user, request);
        BusinessAssert.requireTrue(rows.size() == 1, ErrorCode.NOT_FOUND, "任务不存在");
        return rows.getFirst();
    }

    String context(Run run) {
        var turns = new ArrayDeque<String>();
        Long cursor = run.base();
        while (cursor != null && turns.size() < 8) {
            var rows = db.queryForList("""
                    select v.base_id,left(u.message,1200) as prompt from site_version v
                    join site_run r on r.run_id=v.run_id join chat_history u on u.id=r.user_message_id
                    where v.message_id=? and v.app_id=? and v.session_id=? and u.is_deleted=0
                    """, cursor, run.app(), run.session());
            if (rows.isEmpty()) break;
            turns.addFirst((String) rows.getFirst().get("prompt"));
            cursor = (Long) rows.getFirst().get("base_id");
        }
        if (turns.isEmpty()) {
            var earlier = db.queryForList("""
                    select left(u.message,800) as prompt from site_run r
                    join chat_history u on u.id=r.user_message_id
                    where r.session_id=? and r.app_id=? and r.status='SUCCEEDED' and u.is_deleted=0
                    order by r.created_at desc limit 8
                    """, run.session(), run.app());
            for (var row : earlier.reversed()) turns.addLast((String) row.get("prompt"));
        }
        // Clarifications belong to a particular baseline, not to every later branch.
        var clarifications = db.queryForList("""
                select r.run_id,left(u.message,800) as prompt,left(a.message,800) as answer from site_run r
                join chat_history u on u.id=r.user_message_id join chat_history a on a.id=r.message_id
                where r.session_id=? and r.app_id=? and r.intent in ('CHAT','CLARIFY') and r.status='SUCCEEDED'
                and (r.base_id=? or (r.base_id is null and ? is null))
                order by r.created_at desc limit 8
                """, run.session(), run.app(), run.base(), run.base());
        for (var row : clarifications.reversed()) {
            String turn = "用户：" + row.get("prompt") + "\n回复：" + row.get("answer");
            var options = storedOptions((String) row.get("run_id"));
            if (!options.isEmpty()) turn += "\n选项：" + String.join("|", options);
            turns.addLast(turn);
        }
        String body = String.join("\n", turns);
        if (summaries == null) return body;
        return summaries.withMemory(body, summaries.recallApp(run.session()));
    }

    /** 过程表缺失时仍返回任务结果，选项只是附加信息。 */
    private List<String> storedOptions(String runId) {
        if (runId == null || runId.isBlank()) return List.of();
        try {
            var rows = db.queryForList("select trace from site_run_trace where run_id=?", runId);
            return rows.isEmpty() ? List.of() : optionList((String) rows.getFirst().get("trace"));
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private List<String> optionList(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        var node = versions.json(raw);
        if (node == null || !node.path("options").isArray()) return List.of();
        var options = new ArrayList<String>();
        for (var item : node.path("options")) {
            if (item.isTextual() && !item.asText().isBlank()) options.add(item.asText());
            if (options.size() == 4) break;
        }
        return options;
    }

    void stage(Run run, String stage, String intent, int attempt) {
        int count = db.update("""
                update site_run set stage=?,intent=?,attempt=?,updated_at=current_timestamp(3)
                where run_id=? and status='RUNNING'
                """, stage, intent, attempt, run.id());
        if (count != 1) throw new CancellationException();
    }

    void saveTrace(String id, String trace) {
        db.update("""
                insert into site_run_trace(run_id,trace) values(?,?)
                on duplicate key update trace=values(trace),updated_at=current_timestamp(3)
                """, id, trace);
    }

    /** 仅所有者可看。迁移前的旧版本没有任务记录，只返回版本自带的素材和校验。 */
    Map<String,Object> trace(long app, long user, Long message, String request) {
        BusinessAssert.requireTrue((message == null) != (request == null), ErrorCode.PARAMS_INVALID, "请指定版本或任务");
        String filter = message == null ? " and r.request_id=?" : " and r.message_id=?";
        var rows = db.query("""
                select r.run_id,r.status,r.stage,r.attempt,r.failure,r.intent,t.trace,v.assets,v.validation from site_run r
                join app a on a.id=r.app_id and a.is_deleted=0 and a.user_id=r.user_id
                join chat_session s on s.id=r.session_id and s.is_deleted=0 and s.user_id=r.user_id
                left join site_run_trace t on t.run_id=r.run_id
                left join site_version v on v.run_id=r.run_id
                where r.app_id=? and r.user_id=?""" + filter, (rs, i) -> {
            Map<String,Object> view = new LinkedHashMap<>();
            view.put("runId", rs.getString(1));
            view.put("status", rs.getString(2));
            view.put("stage", rs.getString(3));
            view.put("attempt", rs.getInt(4));
            view.put("error", rs.getString(5));
            view.put("intent", rs.getString(6));
            view.put("trace", versions.json(rs.getString(7)));
            versions.describe(view, rs.getString(8), rs.getString(9));
            view.values().removeIf(Objects::isNull);
            return view;
        }, app, user, message == null ? request : message);
        if (rows.isEmpty() && message != null) {
            rows = db.query("""
                    select v.assets,v.validation from chat_history h
                    join app a on a.id=h.app_id and a.is_deleted=0 and a.user_id=?
                    left join site_version v on v.message_id=h.id
                    where h.app_id=? and h.id=? and h.message_type='ai' and h.is_deleted=0
                    """, (rs, i) -> {
                Map<String,Object> view = new LinkedHashMap<>();
                view.put("runId", "");
                view.put("status", "SUCCEEDED");
                versions.describe(view, rs.getString(1), rs.getString(2));
                return view;
            }, user, app, message);
        }
        BusinessAssert.requireTrue(rows.size() == 1, ErrorCode.NOT_FOUND, "没有可查看的执行过程");
        return rows.getFirst();
    }

    boolean stop(String id, boolean cancel, String code, String reason) {
        return db.update("""
                update site_run set status=?,error_code=?,failure=?,updated_at=current_timestamp(3)
                where run_id=? and status='RUNNING'
                """, cancel ? "CANCELLED" : "FAILED", code, reason, id) == 1;
    }

    @Transactional(rollbackFor = Exception.class)
    public void commit(Run run, String prompt, String reply, boolean publish, SiteVersions.Candidate candidate) {
        commit(run, prompt, reply, null, publish, candidate);
    }

    @Transactional(rollbackFor = Exception.class)
    public void commit(Run run, String prompt, String reply, String reasoning, boolean publish,
                       SiteVersions.Candidate candidate) {
        access.owner(run.app(), run.session(), run.user(), true);
        if (candidate != null) {
            // Compare to the head observed at start, not the explicitly selected (possibly older) base.
            Long head = db.queryForObject("select edit_id from site_state where app_id=? for update", Long.class, run.app());
            if (!Objects.equals(head, run.expectedHead())) {
                throw new BusinessException(ErrorCode.DATA_CONFLICT, "已有新版本，请刷新后选择基线重试");
            }
        }
        long userMessage = history.addMessage(run.app(), run.session(), prompt, "user", run.user());
        long message = reasoning == null || reasoning.isBlank()
                ? history.addMessage(run.app(), run.session(), reply, "ai", run.user())
                : history.addMessage(run.app(), run.session(), reply, "ai", run.user(), reasoning);
        db.update("update chat_history set parent_id=? where id=?", run.base(), userMessage);
        db.update("update chat_history set parent_id=? where id=?", userMessage, message);
        if (candidate != null) {
            versions.save(run.app(), run.session(), message, run.base(), run.id(), candidate);
            db.update("update site_state set edit_id=? where app_id=?", message, run.app());
        }
        int count = db.update("""
                update site_run set status='SUCCEEDED',stage='DONE',user_message_id=?,message_id=?,
                publish_requested=?,updated_at=current_timestamp(3) where run_id=? and status='RUNNING'
                """, userMessage, message, publish, run.id());
        if (count != 1) throw new CancellationException();
    }
}
