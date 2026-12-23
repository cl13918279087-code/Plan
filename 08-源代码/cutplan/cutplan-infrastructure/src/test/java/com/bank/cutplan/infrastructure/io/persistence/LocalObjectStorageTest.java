package com.bank.cutplan.infrastructure.io.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 本地对象存储（T-S4-03）。
 *
 * <p>只盯三类会「静默出错」的分支：越界键必须被拦（拦住的是路径穿越）、
 * 读不到文件与写不进文件都必须抛出来（否则导出任务成功返回但文件根本不存在）。
 */
class LocalObjectStorageTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("带子目录的键：父目录自动补建，读回内容一致")
    void putCreatesParentDirectories() {
        LocalObjectStorage storage = new LocalObjectStorage(tempDir.toString());

        storage.put("exports/1024/a.xlsx", new byte[] {1, 2, 3});

        assertThat(Files.exists(tempDir.resolve("exports/1024/a.xlsx"))).isTrue();
        assertThat(storage.get("exports/1024/a.xlsx")).containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("越界键（../）被拒绝，不会真的写到根目录之外")
    void rejectsKeyEscapingRoot() throws IOException {
        LocalObjectStorage storage = new LocalObjectStorage(tempDir.toString());
        Path outside = tempDir.getParent().resolve("escaped.txt");

        assertThatThrownBy(() -> storage.put("../escaped.txt", new byte[] {9}))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("非法的对象键");
        assertThatThrownBy(() -> storage.get("../../etc/passwd"))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.exists(outside)).isFalse();
    }

    @Test
    @DisplayName("读不到文件时抛出，不返回空数组")
    void getMissingFileFails() {
        LocalObjectStorage storage = new LocalObjectStorage(tempDir.toString());

        assertThatThrownBy(() -> storage.get("exports/1024/missing.xlsx"))
            .isInstanceOf(UncheckedIOException.class)
            .hasMessageContaining("读取文件失败：exports/1024/missing.xlsx");
    }

    @Test
    @DisplayName("根目录被占成普通文件时写入失败要抛出，不能假装写出去了")
    void putUnderFileAsRootFails() throws IOException {
        Path occupied = tempDir.resolve("occupied.bin");
        Files.write(occupied, new byte[] {0});
        LocalObjectStorage storage = new LocalObjectStorage(occupied.toString());

        assertThatThrownBy(() -> storage.put("exports/a.xlsx", new byte[] {1}))
            .isInstanceOf(UncheckedIOException.class)
            .hasMessageContaining("导出文件落盘失败：exports/a.xlsx");
    }
}
