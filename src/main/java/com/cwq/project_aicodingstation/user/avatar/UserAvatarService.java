package com.cwq.project_aicodingstation.user.avatar;

import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import com.cwq.project_aicodingstation.common.utils.BusinessAssert;
import com.cwq.project_aicodingstation.user.entity.SysUser;
import com.cwq.project_aicodingstation.user.service.SysUserService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;

@Service
public class UserAvatarService {

    @Resource
    private UserAvatarStore store;

    @Resource
    private SysUserService sysUserService;

    public String resolve(long userId, String avatar) {
        return store.localize(userId, avatar);
    }

    public String saveUpload(long userId, MultipartFile file) {
        BusinessAssert.notNull(file, ErrorCode.PARAMS_MISSING, "请选择头像图片");
        BusinessAssert.failIf(file.isEmpty(), ErrorCode.PARAMS_INVALID, "头像图片为空");
        BusinessAssert.failIf(file.getSize() > AvatarImage.MAX_BYTES, ErrorCode.PARAMS_INVALID, "头像不能超过 2MB");
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.PARAMS_INVALID, "头像读取失败");
        }
        String stored = store.storeBytes(userId, bytes);
        SysUser user = sysUserService.getById(userId);
        BusinessAssert.notNull(user, ErrorCode.NOT_FOUND, "用户不存在");
        user.setUserAvatar(stored);
        user.setUpdateTime(LocalDateTime.now());
        BusinessAssert.requireTrue(sysUserService.updateById(user), ErrorCode.SYSTEM_ERROR, "更新头像失败");
        return stored;
    }

    public boolean isExternal(String avatar) {
        return store.isExternal(avatar);
    }
}
