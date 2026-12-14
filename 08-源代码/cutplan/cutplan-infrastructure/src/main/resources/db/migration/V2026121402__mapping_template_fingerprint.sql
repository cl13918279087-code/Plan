-- T-S4-01：映射配置要记下「配它时的模板指纹」。
--
-- 模板一改（指纹就变），原来记的单元格位置可能已经对不上号，
-- 这时必须提示重新映射，而不是拿旧映射硬跑——硬跑的结果是导出的列错位，
-- 错误要到业务方打开文件才发现。
--
-- 指纹是映射的一等属性，所以单独建列，而不是塞进 mapping_json：
-- 塞进 JSON 就得为了「比一次指纹」把整列 JSON 拉出来反序列化。

ALTER TABLE io_mapping_config
    ADD COLUMN template_fingerprint varchar(64) NOT NULL DEFAULT '';

-- 同一模板同一指纹只保留一份映射：重新配置时旧配置作废
CREATE INDEX idx_mapping_template_fingerprint ON io_mapping_config(template_id, template_fingerprint);
