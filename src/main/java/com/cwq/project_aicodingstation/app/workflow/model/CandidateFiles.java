package com.cwq.project_aicodingstation.app.workflow.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

final class CandidateFiles {
    private CandidateFiles() {
    }

    static Path resolve(Path root, String relative) {
        Path base = root.toAbsolutePath().normalize();
        Path file = base.resolve(relative).normalize();
        if (file.equals(base) || !file.startsWith(base)) throw new IllegalArgumentException("非法候选路径");
        for (Path part = file; part != null && part.startsWith(base); part = part.getParent()) {
            if (Files.isSymbolicLink(part)) throw new IllegalArgumentException("候选目录不允许符号链接");
        }
        return file;
    }

    /** 用新文件替换目录项，即使调用方用硬链接复制也不会写穿基线。 */
    static void write(Path root, String name, byte[] content) {
        SiteModel.checkCancelled();
        Path target = resolve(root, name);
        try {
            Files.createDirectories(target.getParent());
            Path temp = Files.createTempFile(target.getParent(), ".candidate-", ".tmp");
            try {
                Files.write(temp, content);
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("候选文件写入失败", e);
        }
    }
}
