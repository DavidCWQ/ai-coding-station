package com.cwq.project_aicodingstation.user.controller;

import com.cwq.project_aicodingstation.common.response.BaseResponse;
import com.cwq.project_aicodingstation.common.utils.ResultUtils;
import com.cwq.project_aicodingstation.user.avatar.AvatarImage;
import com.cwq.project_aicodingstation.user.avatar.UserAvatarService;
import com.cwq.project_aicodingstation.user.avatar.UserAvatarStore;
import com.cwq.project_aicodingstation.user.entity.SysUser;
import com.cwq.project_aicodingstation.user.service.SysUserService;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.file.Path;
import java.time.Duration;

@RestController
public class UserAvatarController {

    @Resource
    private UserAvatarStore store;

    @Resource
    private UserAvatarService avatarService;

    @Resource
    private SysUserService sysUserService;

    /** 浏览器能打开外链、服务器却拉不下来时，由已登录用户把图片交上来保存。 */
    @PostMapping(value = "/user/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public BaseResponse<String> uploadMyAvatar(@RequestPart("file") MultipartFile file,
                                               HttpServletRequest request) {
        SysUser current = sysUserService.getLoginUser(request);
        return ResultUtils.success(avatarService.saveUpload(current.getId(), file));
    }

    @GetMapping("/avatars/{fileName}")
    public ResponseEntity<FileSystemResource> serve(@PathVariable String fileName) {
        Path file = store.resolvePublicFile(fileName);
        if (file == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(AvatarImage.contentTypeFor(fileName)))
                .cacheControl(CacheControl.maxAge(Duration.ofDays(7)).cachePublic())
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(file));
    }
}
