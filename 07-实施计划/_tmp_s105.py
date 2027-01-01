# -*- coding: utf-8 -*-
"""S-105 收尾回写：切片说明 105 + 台账 V1.281 + 队列 §零/§一/S-105 行/执行日志。"""
import io, os

ROOT = "/Users/clzxr/Cework/cework项目/投产分时计划"
Q = os.path.join(ROOT, "07-实施计划/二期质量_推进队列.md")
L = os.path.join(ROOT, "07-实施计划/投产分时计划系统_遗留问题台账_V1.0.md")
DOC = os.path.join(ROOT, "07-实施计划/切片说明/投产分时计划系统_需求V2.0切片105_模板存量清成员与实例化只落调用者_V1.0.md")

SLICE = """# 需求 V2.0 切片 105：模板存量清成员 + 实例化只落调用者 OWNER（G-88-1 关闭）

- 切片号：S-105（后端缺陷修复 + DDL 迁移）
- 日期：2027-01-01
- 依据：陈黎 2027-01-01 10:45 全批；G-88-1（S-88 登记，S-87「模板不带成员」的存量尾巴）
- 结论：**G-88-1 关闭**；G-89-1（dataScope 继承）仍待口径，S-107 处理

## 一、缺陷（修复前）

S-87 起「存为模板」不再导出 `plan_member`，但**存量**模板骨架 JSON 里仍留着 `members`
（含 `userId` / `role` / `dataScope`），且 S-85 起实例化仍按骨架把模板成员逐行拷进新计划：
①模板是全局只读快照，历史持有人信息不该再被分发；②骨架里的 `dataScope` 是悬空 id 串
（迁移无 stage/system 主数据表），拷进新计划等于把失义数据当权限配置落库；
③调用者虽被强制为 OWNER，其余角色（含被降级的原 OWNER、VIEWER）仍静默进新计划成员表，
用户在建好的计划里能看到、且无从判断来源。

## 二、修复（1 生产 + 1 迁移 + 2 测试 + 1 新 IT）

| 文件 | 改动 |
|---|---|
| `db/migration/V2027010101__plan_template_clear_members.sql`（新） | `UPDATE plan_template SET structure = jsonb_set(structure,'{members}','[]')` 仅当 `jsonb_typeof(structure->'members')='array'` 且 `<> '[]'`；只动 members，tasks/dependencies/calendar/fields 一字不动；不碰 `updated_at`/`updated_by`；幂等（重复执行影响 0 行）。**坑**：两个条件不保证短路，`jsonb_array_length` 对 jsonb null/标量会抛 `cannot get array length of a scalar` 整笔失败 → 判空改用 `<> '[]'::jsonb` |
| `application/plan/PlanTemplateInstantiationService` | `materializeStructure` 成员段不再拷贝模板成员：只落调用者一名 `OWNER`；骨架里若仍有调用者本人的历史行，只取其 `dataScope`（存量兼容），其余角色（原 OWNER / EDITOR / VIEWER）一律不落 |

## 三、用例（+3，均为真库 IT）

- `TemplateMembersCleanupIT`（新，3 例，failsafe 真库）：存量骨架 members 清成 `[]` 且 tasks/fields 一字不动、第二次执行影响 0 行；无 members 键 / 已是空数组 / 非数组（null）三行都不碰（不替业务校验兜底）；审计列 `updated_by`/`updated_at` 保持原值
- `PlanTemplateStructureMaterializeTest`（改断言，7 例不变）：只落调用者 OWNER，模板成员一条不拷；调用者本人已在模板时只落一行且取其 dataScope
- `TemplatePlanInstantiationIT`（改断言，3 例）：新计划 `plan_member` 恰好 1 行（调用者 OWNER），模板原成员 1001 为 0 行；回滚场景会话内同样 1 行

不可达分支：无新增。`WHERE` 两条件对 jsonb 任意类型均合法求值，脚本无「标量 members 抛异常」路径。

## 四、DDL 真库执行

迁移随 Flyway `classpath:db/migration` 在真库（Postgres 测试容器）整库迁移中执行通过；
`TemplateMembersCleanupIT` 三个用例再直接执行脚本本体核对影响行数与幂等（内存库/纯文本断言无效）。
本地 `cutplan_dev` / `cutplan_demo` 的 `plan_template` 均为 0 行，无需另做存量补跑。

## 五、验证

全量 `mvn -o verify -DskipITs=false`：七模块 **2143** 例（832+518+246+231+287+15+14）0 失败 0 错误 0 跳过 /
行覆盖 **97.44%**（9877/10137）。前端零改动 654 例 / 74 文件。新增 1 个迁移脚本，不改接口契约。
"""

def prepend_after(path, marker, text):
    src = io.open(path, encoding="utf-8").read()
    i = src.index(marker) + len(marker)
    src = src[:i] + text + src[i:]
    io.open(path, "w", encoding="utf-8").write(src)

# ---------- 1. 切片说明 ----------
io.open(DOC, "w", encoding="utf-8").write(SLICE)

# ---------- 2. 台账 V1.281 ----------
led = io.open(L, encoding="utf-8").read()
assert "| V1.281 |" not in led, "台账已存在 V1.281"
row = ("| V1.281 | 2027-01-01 21:55 | **需求 V2.0 实施 · 切片 S-105（模板存量清成员 + 实例化只落调用者 OWNER，G-88-1 关闭，后端缺陷修复 + DDL 迁移）**："
    "§三点五 恢复——上轮 20:32 开工被超时终止（残留锁 48 分钟），清锁；工作区留 3 改 2 新（代码未提交），"
    "`git stash push -u` 导出 `/tmp/wip-20270101-2120.patch` 后 `stash pop` 取回续做，全量验证后以 `7b4ff3c` 提交推送。"
    "缺陷：S-87 起存为模板不再导出成员，但存量骨架 JSON 仍带 `members`（userId/role/dataScope），S-85 起实例化仍把模板成员逐行拷进新计划 → "
    "历史持有人被继续分发、悬空 dataScope 串当权限落库、调用者之外的角色静默进成员表。"
    "修（1 生产 + 1 迁移 + 2 测试 + 1 新 IT）：新增迁移 `V2027010101__plan_template_clear_members.sql` 只把 `structure->'members'` 清成 `[]`（"
    "tasks/dependencies/calendar/fields 一字不动、不碰 updated_at/updated_by、幂等；**坑**：WHERE 两条件不保证短路，`jsonb_array_length` 对 jsonb null/标量抛 "
    "`cannot get array length of a scalar` 整笔失败 → 判空改 `<> '[]'::jsonb`）；`PlanTemplateInstantiationService.materializeStructure` 成员段只落调用者一名 OWNER，"
    "骨架里若仍读到调用者本人历史行仅取其 dataScope，原 OWNER/EDITOR/VIEWER 一律不落。"
    "用例 +3（`TemplateMembersCleanupIT` 新 3 例真库：清成员不动其余字段且幂等 / 缺键·空数组·非数组三行都不碰 / 审计列保持；`PlanTemplateStructureMaterializeTest` 7 例与 "
    "`TemplatePlanInstantiationIT` 3 例改断言为新口径）。DDL 真库执行：随 Flyway 整库迁移通过 + IT 直接执行脚本本体核对影响行数。"
    "全量 `mvn -o verify -DskipITs=false`：七模块 **2143** 例（832+518+246+231+287+15+14）0 失败 0 跳过 / 行覆盖 **97.44%**（9877/10137）；前端零改动 654 例 / 74 文件。"
    "**G-88-1 关闭**；余 **S-106~S-107 已获批待做；G-89-1 / G-94-1 / G-95-1 / G-108-1 / G-109-1** 待口径 | 2143(后端)/654(前端) | 97.44% |\n")
lines = led.split("\n")
# 追加到台账表末尾：找最后一行以 '| V1.28' 或 '| V1.280' 开头的行
idx = max(i for i, l in enumerate(lines) if l.startswith("| V1.28"))
lines.insert(idx + 1, row.rstrip("\n"))
io.open(L, "w", encoding="utf-8").write("\n".join(lines))

# ---------- 3. 队列 ----------
q = io.open(Q, encoding="utf-8").read()

update = ("> **2027-01-01 21:55 更新（S-105 · 模板存量清成员 + 实例化只落调用者 OWNER，后端缺陷修复 + DDL 迁移，**G-88-1 关闭**）**："
  "§三点五 恢复——上轮 20:32 开工被超时终止（残留锁 48 分钟），清锁；工作区留 3 改 2 新（代码未提交），"
  "`git stash push -u` 导出 `/tmp/wip-20270101-2120.patch` 后 `stash pop` 取回续做。缺陷：S-87 起存为模板不再导出成员，但存量骨架 JSON 仍带 `members`、"
  "S-85 起实例化仍把模板成员逐行拷进新计划 → 历史持有人继续被分发、悬空 dataScope 当权限落库、调用者之外角色静默进成员表。"
  "修：新增迁移 `V2027010101__plan_template_clear_members.sql`（只清 `structure->'members'` 为 `[]`，其余字段与审计列不动、幂等；"
  "坑：WHERE 两条件不短路，`jsonb_array_length` 对 jsonb null/标量整笔失败 → 判空改 `<> '[]'::jsonb`）；"
  "`materializeStructure` 成员段只落调用者一名 OWNER（调用者本人历史行仅取 dataScope），其余角色一律不落。"
  "用例 +3：`TemplateMembersCleanupIT` 新增 3 例（真库：清成员不动其余且幂等 / 缺键·空数组·非数组不碰 / 审计列保持）；"
  "`PlanTemplateStructureMaterializeTest` 7 例与 `TemplatePlanInstantiationIT` 3 例改断言。DDL 真库执行（Flyway 整库迁移 + IT 直跑脚本本体）。"
  "全量 `mvn -o verify -DskipITs=false`：七模块 **2143** 例（832+518+246+231+287+15+14）0 失败 0 跳过 / 行覆盖 **97.44%**（9877/10137）；"
  "前端零改动 654 例 / 74 文件。**G-88-1 关闭**。余 **S-106~S-107 已获批待做；G-89-1 / G-94-1 / G-95-1 / G-108-1 / G-109-1** 待口径。"
  "下一轮做 **S-106**（G-94-1 / G-95-1：坏骨架行跳过并标记 + schemaVersion 缺键按 v1 + 软删/停用版本端点）。\n")

anchor = "> **2027-01-01 19:05 更新（S-104 收尾轮"
assert q.count(anchor) == 1
q = q.replace(anchor, update + anchor, 1)

old_base = ("- 最近提交：`S-104` 模板汇总窗口随子任务回卷（后端缺陷修复，G-92-1 关闭）\n"
  "- 用例：前端 **654**（最近代码切片 S-80，74 文件，`vue-tsc` 通过）；后端 **2140** 全量 0 失败 0 跳过（S-104 `mvn -o verify -DskipITs=false`，七模块 832+518+246+228+287+15+14）\n"
  "- 覆盖率：全项目 **97.44%**（9883/10143，六模块 jacoco LINE 汇总；S-104 全量 verify 实测）")
new_base = ("- 最近提交：`S-105` 模板存量清成员 + 实例化只落调用者 OWNER（后端缺陷修复 + DDL 迁移，G-88-1 关闭）\n"
  "- 用例：前端 **654**（最近代码切片 S-80，74 文件，`vue-tsc` 通过）；后端 **2143** 全量 0 失败 0 跳过（S-105 `mvn -o verify -DskipITs=false`，七模块 832+518+246+231+287+15+14）\n"
  "- 覆盖率：全项目 **97.44%**（9877/10137，六模块 jacoco LINE 汇总；S-105 全量 verify 实测）")
assert old_base in q
q = q.replace(old_base, new_base, 1)

old_row = "| S-105 | TODO |"
assert q.count(old_row) == 1
q = q.replace(old_row, "| S-105 | DONE |", 1)
# 在 S-105 行末尾补结果
old_tail = "| 26k / 16 | 组二；DDL 须真库执行 |"
assert q.count(old_tail) == 1
q = q.replace(old_tail, "| 26k / 16 | 组二；完成 2027-01-01 21:55（代码 `7b4ff3c`）：后端 2140→**2143** 例 0 失败 / 行覆盖 **97.44%**（9877/10137）；新增迁移 V2027010101（真库执行 + `TemplateMembersCleanupIT` 3 例）；**G-88-1 关闭** |", 1)

log_anchor = "## 四、执行日志\n"
logline = ("- 2027-01-01 21:55 **S-105 DONE**（模板存量清成员 + 实例化只落调用者 OWNER，后端缺陷修复 + DDL 迁移，G-88-1 关闭）："
  "§三点五 恢复（上轮 20:32 残留锁 48 分钟、工作区 3 改 2 新未提交，stash 导出 `/tmp/wip-20270101-2120.patch` 后取回续做）；"
  "迁移 V2027010101 清 `structure->'members'`（幂等、不动其它字段与审计列）+ `materializeStructure` 只落调用者 OWNER；"
  "用例 +3（真库 IT）；七模块 **2143** 例 0 失败 0 跳过 / 行覆盖 **97.44%**（9877/10137）；前端零改动 654 例 / 74 文件。余 S-106~S-107 已获批；下一轮做 S-106。\n")
assert q.count(log_anchor) == 1
q = q.replace(log_anchor, log_anchor + logline, 1)

io.open(Q, "w", encoding="utf-8").write(q)
print("OK")
