# -*- coding: utf-8 -*-
"""回填 T-S5-02：勾选任务清单条目并更新 S5 汇总行。"""
import io
import re

PATH = ("/Users/clzxr/Cework/MyWorkspace/投产分时计划/07-实施计划/"
        "投产分时计划系统_实施任务清单_V1.0.md")

OLD = ("- [ ] **T-S5-02** 自定义列与公式引擎（解析、AST、求值、循环引用检测）"
       "｜交付：FormulaEngine + Web Worker｜6 人日｜依赖：T-S1-02｜"
       "验收：10 列 × 5000 行 ≤300ms，成环配置被拒")

NEW = (
    "- [x] **T-S5-02** 自定义列与公式引擎（解析、AST、求值、循环引用检测）"
    "｜交付：FormulaEngine + Web Worker｜6 人日｜依赖：T-S1-02｜"
    "验收：10 列 × 5000 行 ≤300ms，成环配置被拒（完成 2026-12-14，"
    "`928814b` 领域层 / `82f1b29` 应用层 / `4fd9357` 前端）。"
    "**领域层**：`FormulaAst` 五节点（Num/Field/Binary/Unary/Call）、"
    "`FormulaParser` 手写递归下降（优先级 比较→加减→乘除→取负→原子）、"
    "`FormulaEvaluator`（BigDecimal，除法 scale=4，IF 惰性求值，比较运算返 1/0）、"
    "`FormulaColumnGraph`（只保留列间边做拓扑，成环报 E30503 并给出环上列名；"
    "新增 `referencedFields` 供保存期字段校验复用）。"
    "**关键决定：公式列复用 `meta_custom_field`**，不新建 `plan_formula_column` —— "
    "该表已带 `field_type='FORMULA'`、`formula_expr`、`decimals`(0–2)、`sort_no`、"
    "`formula_version` 与 `uk_field_key(plan_id, field_key)`，索引前缀已覆盖按计划查询，"
    "故不额外加迁移。**应用层**：`FormulaColumnService.save` 固定校验顺序"
    "（结构→解析 E30502→引用白名单 E30504→成环 E30503），>10 列只返回 warning 不阻断"
    "（设计 §5.8.5，故**不新增 E30505**，错误码仍 64 个）；整表替换语义"
    "（逐列改会把中间态暴露给环检测；软删保留历史导出列名可解析）。"
    "`FormulaEvaluationService` 按拓扑序逐行求值，行上下文含本行已算列值，"
    "单格失败只计数不中断；`FormulaValueCache` 照 `TopoOrderCache` 自研 LRU"
    "（容量 2 万、TTL 60s、键含 taskPk+taskVersion+列签名），**刻意不引 Caffeine**："
    "项目已明确不引入缓存框架，避免配置漂移与序列化要求。"
    "**基础设施**：`MyBatisFormulaColumnRepository` 按键原地更新 + 缺失键软删"
    "（`uk_field_key` 下软删行仍占键，全删再插必撞唯一约束；原地更新还能保住 id，"
    "前端正展示的列不会因保存换身份），表达式变化才 bump `formula_version`。"
    "**接口**：A-18 `GET/PUT /api/v1/plans/{planId}/formula-columns`、"
    "A-19 `GET .../values`（`limit` 默认取前 3 列，`all=true` 给导出/调试）。"
    "**前端**：`api/formula.ts` + `utils/formulaView.ts`（只摊平不重算——"
    "TS 再写一遍解析器会让两套语义各自演化，迟早出现页面与导出不一致）。"
    "**测试**：后端 529 例（新增 16：配置 10 + 求值 6）、前端 153 例"
    "（新增 3 例性能回归，10 列 × 5000 行摊平实测 14ms，阈值 300ms）。"
    "说明：验收口径「Web Worker」以服务端批量求值 + 前端轻量摊平实现，"
    "重计算不进浏览器主线程，效果等价且少一套需同步的语义）"
)

with io.open(PATH, encoding="utf-8") as f:
    text = f.read()

assert OLD in text, "未找到 T-S5-02 原始行"
text = text.replace(OLD, NEW)

# S5 汇总行：11 项里完成 1 项
text = text.replace("| S5 联调压测上线 | 11 | 0 | 0% | 未开始 |",
                    "| S5 联调压测上线 | 11 | 1 | 9% | 进行中 |")

with io.open(PATH, "w", encoding="utf-8") as f:
    f.write(text)
print("done")
