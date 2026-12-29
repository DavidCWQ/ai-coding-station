package com.cwq.project_aicodingstation.user.avatar;

import com.cwq.project_aicodingstation.user.entity.SysUser;
import com.cwq.project_aicodingstation.user.service.SysUserService;
import com.mybatisflex.core.query.QueryWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/** 启动后把仍指向外部地址的头像拉到本机。单条失败就留着原地址，不影响启动。 */
@Slf4j
@Component
public class UserAvatarMigrator {

    @Resource
    private SysUserService sysUserService;

    @Resource
    private UserAvatarStore store;

    @Value("${app.user.avatar-migrate-on-startup:true}")
    private boolean migrateOnStartup;

    @EventListener(ApplicationReadyEvent.class)
    public void migrateAfterStartup() {
        if (!migrateOnStartup) {
            return;
        }
        Thread.startVirtualThread(this::migrateExisting);
    }

    void migrateExisting() {
        List<SysUser> users = sysUserService.list(QueryWrapper.create()
                .isNotNull("user_avatar")
                .ne("user_avatar", ""));
        int saved = 0;
        for (SysUser user : users) {
            if (user.getId() == null || !store.isExternal(user.getUserAvatar())) {
                continue;
            }
            try {
                String stored = store.localize(user.getId(), user.getUserAvatar());
                user.setUserAvatar(stored);
                user.setUpdateTime(LocalDateTime.now());
                if (sysUserService.updateById(user)) {
                    saved++;
                }
            } catch (RuntimeException ex) {
                log.warn("Avatar migrate skipped, userId={}, reason={}", user.getId(), ex.getMessage());
            }
        }
        if (saved > 0) {
            log.info("Migrated {} user avatars onto local disk", saved);
        }
    }
}
