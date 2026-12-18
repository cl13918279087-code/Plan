package com.bank.cutplan.infrastructure.io.persistence;

import com.bank.cutplan.io.domain.repository.ObjectStorage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 本地文件系统的对象存储实现（T-S4-03）。
 *
 * <p>开发与测试环境用：真实 MinIO 要到 S5-01 联调时才有 endpoint 与凭据，
 * 但「导出 → 存文件 → 下载」这条链路必须先跑通，所以先把同一端口用本地磁盘实现一遍。
 * 生产环境换成 MinIO 实现即可，用例层与用例代码一行不用改。
 */
public class LocalObjectStorage implements ObjectStorage {

    private final Path root;

    public LocalObjectStorage(String rootPath) {
        this.root = Paths.get(rootPath);
    }

    @Override
    public String put(String key, byte[] content) {
        Path target = resolve(key);
        try {
            // key 不含子目录时 resolve 出来的路径就在根下，getParent() 返回 null，
            // 直接 createDirectories 会 NPE（SpotBugs NP_NULL_ON_SOME_PATH_FROM_RETURN_VALUE）。
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(target, content);
        } catch (IOException e) {
            throw new UncheckedIOException("导出文件落盘失败：" + key, e);
        }
        return key;
    }

    @Override
    public byte[] get(String key) {
        try {
            return Files.readAllBytes(resolve(key));
        } catch (IOException e) {
            throw new UncheckedIOException("读取文件失败：" + key, e);
        }
    }

    /** 解析对象键：不允许越出根目录（键来自外部输入）。 */
    private Path resolve(String key) {
        Path target = root.resolve(key).normalize();
        if (!target.startsWith(root.normalize())) {
            throw new IllegalArgumentException("非法的对象键：" + key);
        }
        return target;
    }
}
