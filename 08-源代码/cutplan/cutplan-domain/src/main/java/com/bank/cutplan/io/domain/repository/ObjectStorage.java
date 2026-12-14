package com.bank.cutplan.io.domain.repository;

/**
 * 对象存储端口（T-S4-03）。
 *
 * <p>导出文件不进数据库：几十万行的 Excel 存 jsonb 会把库撑爆，
 * 也不该让数据库承担文件分发。文件放对象存储，库里只留一个令牌。
 */
public interface ObjectStorage {

    /**
     * 存一个对象。
     *
     * @param key    对象键
     * @param content 内容
     * @return 文件令牌（下载时用它换地址）
     */
    String put(String key, byte[] content);

    /**
     * 取对象内容。
     *
     * @param key 对象键
     * @return 内容
     */
    byte[] get(String key);

    /**
     * 取下载地址。
     *
     * @param fileToken 文件令牌
     * @return 下载地址
     */
    String downloadUrl(String fileToken);
}
