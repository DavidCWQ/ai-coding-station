package com.cwq.project_aicodingstation.app.workflow;

import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.utils.BusinessAssert;
import com.mybatisflex.core.datasource.FlexDataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** A migrated application cannot fall back to destructive v1 writes after a flag rollback. */
@Component
public class SiteAccess {
    final JdbcTemplate db;
    private final Set<String> rollout;

    /** Join the MyBatis-Flex transaction so JdbcTemplate and chat history writes share one connection. */
    @Autowired
    public SiteAccess(@Qualifier("dataSource") DataSource mysql, SqlSessionFactory sessions,
                      @Value("${site.rollout:}") String allow) {
        this(transactional(mysql, sessions.getConfiguration().getEnvironment().getDataSource()), allow);
    }

    private static DataSource transactional(DataSource mysql, DataSource flex) {
        if (flex instanceof FlexDataSource source && source.getDefaultDataSource() == mysql) return source;
        throw new IllegalStateException("建站工作流需要与 MyBatis-Flex 共用主数据源");
    }

    public SiteAccess(DataSource mysql, String allow) {
        db = new JdbcTemplate(mysql);
        rollout = Arrays.stream(allow.split(",")).map(String::trim).collect(Collectors.toSet());
    }

    public boolean writable(long appId) {
        return rollout.contains("*") || rollout.contains(Long.toString(appId));
    }

    public boolean managed(long appId) {
        return writable(appId) || !db.queryForList("select app_id from site_state where app_id=?", appId).isEmpty();
    }

    public void requireLegacy(Long appId) {
        BusinessAssert.notNull(appId, ErrorCode.PARAMS_MISSING, "缺少应用 ID");
        BusinessAssert.requireTrue(!managed(appId), ErrorCode.DATA_CONFLICT, "应用已启用版本工作流，请刷新页面");
    }

    public void requireWritable(Long appId) {
        BusinessAssert.requireTrue(appId != null && writable(appId), ErrorCode.NO_PERMISSION, "建站工作流未启用或已只读");
    }

    String owner(long appId, long sessionId, long userId, boolean lock) {
        var types = db.queryForList("""
                select a.code_gen_type from app a join chat_session s on s.app_id=a.id
                where a.id=? and a.user_id=? and s.id=? and s.user_id=?
                and a.is_deleted=0 and s.is_deleted=0
                """ + (lock ? " for update" : ""), String.class, appId, userId, sessionId, userId);
        BusinessAssert.requireTrue(types.size() == 1, ErrorCode.NO_PERMISSION, "应用或会话不可写");
        String type = types.getFirst();
        BusinessAssert.requireTrue("html".equals(type) || "multi_file".equals(type),
                ErrorCode.PARAMS_ERROR, "不支持的建站类型");
        return type;
    }

    void activate(long appId) {
        db.update("insert into site_state(app_id) values(?) on duplicate key update app_id=app_id", appId);
    }
}
