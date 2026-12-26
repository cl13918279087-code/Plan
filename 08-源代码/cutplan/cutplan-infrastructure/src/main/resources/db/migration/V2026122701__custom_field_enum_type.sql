-- S-18b（需求 V2.0）：自定义字段（4.19）持久化所需的两处修正
--
-- 背景见《需求说明书 V2.0》4.19.1~4.19.3 与《需求 V2.0 实施计划 V1.0》S-18。
--
-- 一、ck_field_type 原本只有 ('NUMBER','TEXT','DATE','DURATION','FORMULA','SELECT')，
--     不含 'ENUM'；而领域层（S-18a）按需求 4.19.1 落地的是 TEXT/NUMBER/DATE/ENUM 四类。
--     不放开约束，ENUM 字段在真库上必然 insert 失败（H2/单测都发现不了）。
--     这里只「新增」不「删除」：DURATION/SELECT 可能已有存量行，删掉取值等于让老数据违反约束。
--
-- 二、uk_field_key UNIQUE (plan_id, field_key) 与软删冲突：4.19.4 要求删除是软删
--     （deleted_at），但唯一约束不认 deleted_at，删掉再新建同名列会撞约束——
--     用户看到的是「删了却建不回来」。改成部分唯一索引（只约束未删行），
--     语义与领域层「同计划下列键唯一」一致，同时允许历史删行共存。

ALTER TABLE meta_custom_field
    DROP CONSTRAINT ck_field_type;

ALTER TABLE meta_custom_field
    ADD CONSTRAINT ck_field_type CHECK (field_type IN
        ('NUMBER', 'TEXT', 'DATE', 'DURATION', 'FORMULA', 'SELECT', 'ENUM'));

ALTER TABLE meta_custom_field
    DROP CONSTRAINT uk_field_key;

-- 部分唯一索引：只对未软删的行生效（PG 唯一索引忽略「部分索引条件外」的行）
CREATE UNIQUE INDEX uk_field_key_alive ON meta_custom_field (plan_id, field_key)
    WHERE deleted_at IS NULL;

-- 计划级字段列表按 sort_no 展示（4.19.2），列表查询走这条索引避免全表扫 + 排序
CREATE INDEX idx_custom_field_plan ON meta_custom_field (plan_id, sort_no)
    WHERE deleted_at IS NULL;

COMMENT ON CONSTRAINT ck_field_type ON meta_custom_field IS
    'S-18b/4.19.1 字段类型；ENUM 取代 SELECT 作为枚举列（SELECT 仅存量兼容）';