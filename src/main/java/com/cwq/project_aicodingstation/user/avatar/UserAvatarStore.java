package com.cwq.project_aicodingstation.user.avatar;

import com.cwq.project_aicodingstation.common.error.ErrorCode;
import com.cwq.project_aicodingstation.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 把头像文件放在本机目录。同一用户只保留当前这一张，更新时覆盖。 */
@Component
public class UserAvatarStore {

    public static final String PUBLIC_PREFIX = "/api/avatars/";
    private static final Pattern STORED = Pattern.compile("^/api/avatars/(\\d+)\\.(jpg|jpeg|png|gif|webp)(?:\\?.*)?$");
    private static final Pattern FILE_NAME = Pattern.compile("^(\\d+)\\.(jpg|png|gif|webp)$");
    private static final String[] EXTENSIONS = {"jpg", "png", "gif", "webp"};

    private final Path directory;
    private final AvatarDownloader downloader;

    @Autowired
    public UserAvatarStore(@Value("${app.user.avatar-dir}") String directory, AvatarDownloader downloader) {
        this(Path.of(directory), downloader);
    }

    public UserAvatarStore(Path directory, AvatarDownloader downloader) {
        this.directory = directory;
        this.downloader = downloader;
    }

    public String localize(long userId, String raw) {
        String avatar = raw == null ? "" : raw.trim();
        if (avatar.isEmpty()) {
            delete(userId);
            return "";
        }
        if (isStoredFor(userId, avatar)) {
            Path existing = existingFile(userId);
            if (existing == null) {
                throw invalid("头像文件不存在，请重新填写头像地址");
            }
            return publicPath(userId, extensionOf(existing), hashOf(existing));
        }
        URI uri = parseHttp(avatar);
        return storeBytes(userId, downloader.download(uri));
    }

    public String storeBytes(long userId, byte[] bytes) {
        AvatarImage.Detected detected = AvatarImage.detect(bytes);
        try {
            Files.createDirectories(directory);
            Path temp = directory.resolve(userId + ".tmp");
            Path target = directory.resolve(userId + "." + detected.extension());
            Files.write(temp, bytes);
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            deleteOtherExtensions(userId, detected.extension());
            return publicPath(userId, detected.extension(), hash(bytes));
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "保存头像失败");
        }
    }

    public void delete(long userId) {
        for (String extension : EXTENSIONS) {
            try {
                Files.deleteIfExists(directory.resolve(userId + "." + extension));
            } catch (IOException ex) {
                throw new BusinessException(ErrorCode.SYSTEM_ERROR, "删除旧头像失败");
            }
        }
    }

    public Path resolvePublicFile(String fileName) {
        if (fileName == null || !FILE_NAME.matcher(fileName).matches()) {
            return null;
        }
        Path file = directory.resolve(fileName).normalize();
        if (!file.startsWith(directory.normalize()) || !Files.isRegularFile(file)) {
            return null;
        }
        return file;
    }

    public boolean isExternal(String avatar) {
        if (avatar == null) {
            return false;
        }
        String value = avatar.trim().toLowerCase(Locale.ROOT);
        return value.startsWith("http://") || value.startsWith("https://");
    }

    private boolean isStoredFor(long userId, String avatar) {
        Matcher matcher = STORED.matcher(avatar);
        return matcher.matches() && matcher.group(1).equals(Long.toString(userId));
    }

    private Path existingFile(long userId) {
        for (String extension : EXTENSIONS) {
            Path file = directory.resolve(userId + "." + extension);
            if (Files.isRegularFile(file)) {
                return file;
            }
        }
        return null;
    }

    private void deleteOtherExtensions(long userId, String keep) throws IOException {
        for (String extension : EXTENSIONS) {
            if (!extension.equals(keep)) {
                Files.deleteIfExists(directory.resolve(userId + "." + extension));
            }
        }
    }

    private static URI parseHttp(String avatar) {
        URI uri;
        try {
            uri = URI.create(avatar);
        } catch (IllegalArgumentException ex) {
            throw invalid("头像地址不合法");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ((!scheme.equals("http") && !scheme.equals("https")) || uri.getHost() == null || uri.getHost().isBlank()) {
            throw invalid("头像地址只支持 http 或 https");
        }
        return uri;
    }

    private static String publicPath(long userId, String extension, String hash) {
        return PUBLIC_PREFIX + userId + "." + extension + "?v=" + hash;
    }

    private static String extensionOf(Path file) {
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1);
    }

    private static String hashOf(Path file) {
        try {
            return hash(Files.readAllBytes(file));
        } catch (IOException ex) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "读取头像失败");
        }
    }

    private static String hash(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest, 0, 6);
        } catch (NoSuchAlgorithmException ex) {
            throw new BusinessException(ErrorCode.SYSTEM_ERROR, "保存头像失败");
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.PARAMS_INVALID, message);
    }
}
