# 投产分时计划系统 · 二期质量切片 07：JDBC 数组类型处理器（T-S7-01）

- 文档版本：**V1.0**
- 日期：2026-12-18
- 代码基线：切片 06 收口 `0045ee0`（代码 `ab59371`）
- 结论：新增 **20 例**，全量 **742 例 0 失败**；`cutplan-infrastructure` 行覆盖 **36.0% → 41.4%**（580/1400），全项目单测口径 **73.2% → 74.4%**（4850/6523）；顺带修掉两个读路径缺陷

---

## 一、为什么这四个处理器必须单独测

四个处理器（`PgArrayTypeHandler`、`LongListArrayTypeHandler`、`IntegerListArrayTypeHandler`、`LocalDateListArrayTypeHandler`）只在两处出现：**UNNEST 批量写回**与**原生数组列读写**。普通 CRUD 用例、导入导出、e2e 全都不碰它们——所以它们错了不会有任何红灯，只在特定操作上炸。

错误形态很固定，且都是「业务侧看不懂」的那种：

1. **类型名映射错** → PostgreSQL 报 `cannot cast type xxx[] to bigint[]`，堆栈里全是 JDBC 层；
2. **读回漏判空** → 上层拿到 `null` 而不是空集合，第一次遍历就 NPE；
3. **元素为 null 时强转** → `NullPointerException` 直接顶掉整个页面；
4. **原始类型数组处理错** → 类型没错、行数也没错，但值是「数组里套数组」，数据被静默写坏。

## 二、用例清单（20 例）

### 2.1 `PgArrayTypeHandler`（12 例）

| 场景 | 断言 |
|---|---|
| `Long` 元素 | 推断 `bigint`，元素原样交给驱动 |
| `Integer` 元素 | 推断 `integer`（工期、版本列） |
| `OffsetDateTime` 元素 | 推断 `timestamptz`，**元素原样**（不做时区换算，这正是选 OffsetDateTime 的原因） |
| 空数组 | 回落 `text`（无元素可推断，SQL 侧有显式 `CAST` 兜底） |
| 全 null 数组 | 回落 `text`，**不能因为取首个元素就 NPE** |
| 前导 null | 取首个**非 null** 决定类型（工期列可整段为 null） |
| 未知元素类型 | 回落 `text`，不静默换类型 |
| 下标透传 | `setArray` 收到的下标就是入参下标（批处理错位会串行） |
| 三个读入口 | 列名 / 下标 / `CallableStatement` 读到同一份元素 |
| null 列 | 返回**空数组**而不是 null |
| 原始类型数组 | `long[]` 按元素展开，**不能整块当一个元素** |
| `SerialArray` | RowSet 场景也能读回 |

### 2.2 `LongListArrayTypeHandler` / `IntegerListArrayTypeHandler`（5 例）

- 执行人列表写 `bigint[]`；工作日写 `smallint[]`（1..7，省一半位宽）；
- 读回：`Number` 任意子类型（`Integer`/`Short`/`Long`）都能转，**null 元素跳过**；
- null 列读成空列表，不返回 null。

### 2.3 `LocalDateListArrayTypeHandler`（3 例）

- 节假日写 `date[]`，元素是 `LocalDate[]` 而不是 `List`；
- 读回同时接受 `java.sql.Date` 与 `LocalDate` 两种形态；
- 混入无法识别的元素就跳过，不整列读失败。

> 模块约定：**手写替身，不引 Mockito**。`java.sql.Array` / `PreparedStatement` / `ResultSet` / `CallableStatement` 全部用动态代理，只实现被测类真正调用的入口（`getArray` / `setArray` / `createArrayOf`），基础类型返回值统一兜底。

## 三、顺带修掉的两个缺陷

### 3.1 `PgArrayTypeHandler.read`：原始类型数组被整块包成一个元素

原实现只在 `raw instanceof Object[]` 时按元素返回，否则 `list.add(raw)` 包成单元素数组。驱动回 `long[]`（或任何原始类型数组）时就变成 `Object[]{ long[] }`——`UNNEST` 只拿到 1 行，`u.id` 是数组而不是 bigint，SQL 报类型错；如果目标列恰好是 `text`，则会**静默写入错误数据**。

处置：非 `Object[]` 但 `isArray()` 时用 `java.lang.reflect.Array` 逐元素取，非数组才包单元素。对现有 `Object[]` 路径零行为变化。

### 3.2 `Long/Integer` 列表读回：null 元素直接 NPE

`((Number) item).longValue()` 遇 null 元素抛 NPE，异常从 `ResultMapException` 冒到接口层——**整个计划打不开**，只因为库里某行的 `executor_ids` 有个 null。历史数据迁移、手工改库、旧版本写入都可能造出这种行。

处置：跳过 null 元素。丢一个空执行人 vs 整页 500，取前者；且 null 执行人本身无业务含义。

## 四、实测

| 项 | 切片 06 后 | 切片 07 后 |
|---|---|---|
| 全量单测 | 722 例 | **742 例，0 失败** |
| `cutplan-infrastructure` | 36.0%（500/1390） | **41.4%（580/1400）** |
| 全项目单测口径 | 73.2%（4770/6513） | **74.4%（4850/6523）** |

> 分母从 1390 涨到 1400 是本次新增的 10 行防御代码（原始类型数组展开 + null 跳过 + 注释），不是统计口径变化。

`cutplan-infrastructure` 剩余缺口 820 行，仍以 A/B 两类为主（见切片 06 §1）：`MyBatisTaskRepository` 123、`MyBatisChangeSetRepository` 70、各 `*Mapper.*Row` 27/25/25——**仍不补单测**。

## 五、下一步

1. **切片 08**：`PoiTemplateRenderer`（缺口 46 行）。临时目录 + 2 行样本，验证样式克隆、公式保持、缺模板时的降级。注意仓库里已有 `PoiTemplateRendererTest`，先看它覆盖到哪、补真正缺的分支，不重复写。
2. **切片 09**：预览存储降级外壳、`DefaultPlanExporter` 残余分支。
3. 之后回主线：二期剩余功能项与「等外部」项的推进条件复核。

## 六、变更记录

| 版本 | 日期 | 变更 |
|---|---|---|
| V1.0 | 2026-12-18 | 首版：四个数组类型处理器 20 例，infra 41.4%；修原始类型数组展开、null 元素 NPE 两个缺陷 |
