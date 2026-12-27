-- S-19c1：公式列「摘要任务取值规则」逐列可选（4.20，F-4.20.3）
-- 两条路结果不同，逐列配置而不是全局约定：
--   SELF      = 按摘要任务自身字段代入公式（存量行为，缺省值）
--   AGGREGATE = 把直接子任务在该列上的值按 summary_aggregation 聚合
-- 缺省 SELF 保证存量公式列的数字不因升级而变化。

ALTER TABLE meta_custom_field
    ADD COLUMN summary_rule varchar(16) NOT NULL DEFAULT 'SELF',
    ADD COLUMN summary_aggregation varchar(16) NOT NULL DEFAULT 'SUM';

ALTER TABLE meta_custom_field
    ADD CONSTRAINT ck_summary_rule CHECK (summary_rule IN ('SELF','AGGREGATE'));

ALTER TABLE meta_custom_field
    ADD CONSTRAINT ck_summary_aggregation CHECK (summary_aggregation IN ('SUM','AVG','MIN','MAX','COUNT'));

COMMENT ON COLUMN meta_custom_field.summary_rule IS
    '摘要任务取值规则：SELF=自身字段计算（缺省），AGGREGATE=对直接子任务聚合（仅 FORMULA 列使用）';
COMMENT ON COLUMN meta_custom_field.summary_aggregation IS
    '摘要任务聚合方式（summary_rule=AGGREGATE 时生效）：SUM/AVG/MIN/MAX/COUNT，缺省 SUM';
