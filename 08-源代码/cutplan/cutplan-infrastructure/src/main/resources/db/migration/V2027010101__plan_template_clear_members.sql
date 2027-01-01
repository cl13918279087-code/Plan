-- =============================================================
-- 存量模板骨架清洗：清空 structure.members（G-88-1 / 切片 S-105）
-- 数据库：PostgreSQL 15+
--
-- 背景：
--   S-87 起「存为模板」不再导出计划成员（模板是全局只读快照，不得带成员与操作人），
--   S-105 起实例化也不再拷贝模板成员——新计划只落调用者一名 OWNER。
--   但 S-87 之前落库的存量骨架 JSON 里仍留着 members 数组（含 userId / role / dataScope），
--   既是对外不可见的历史持有人信息，也会在实例化路径被读到（dataScope 为悬空 id 串）。
--
-- 口径：
--   1) 只清 members，tasks / dependencies / calendar / fields 一字不动；
--   2) 已为空数组、缺键、或非数组（结构异常由业务校验 E30509 负责）的行不碰；
--   3) 幂等：重复执行影响 0 行；
--   4) 不改 updated_at / updated_by（迁移不是人工编辑，保留原审计痕迹）。
--
-- 坑（S-105 真库首跑踩到）：WHERE 里的两个条件**不保证短路**，`jsonb_array_length`
--   对 jsonb null / 标量会直接抛 `cannot get array length of a scalar`，整笔迁移失败。
--   故判空改为 `<> '[]'::jsonb`（jsonb 等值比较对任意类型都合法），不调 jsonb_array_length。
-- =============================================================

UPDATE plan_template
SET structure = jsonb_set(structure, '{members}', '[]'::jsonb)
WHERE jsonb_typeof(structure -> 'members') = 'array'
  AND (structure -> 'members') <> '[]'::jsonb;
