# 投产分时计划系统 · 二期质量切片 11：Task 聚合根的还原、复制与属性变更（T-S7-01）

- 文档版本：**V1.0**
- 日期：2026-12-18
- 代码基线：切片 10 收口 `956d777`
- 结论：新增 **21 例**，全量 **812 例 0 失败**；`cutplan-domain` 行覆盖 **75.3% → 79.2%**（1964/2479），全项目单测口径 **76.0% → 77.5%**（5053/6524）；`Task.java` 缺口 **98 → 2 行**

---

## 一、为什么从基础设施层转到领域层

切片 10 之后 `cutplan-infrastructure` 到 48.9%，再往下全是 L-62 说的 A 类（MyBatis 薄封装，357 行）与 B 类（`*Mapper.*Row` 载体，纯字段搬运）——补了也是 mock 测 mock。

而 `cutplan-domain` 还有 613 行未覆盖，且是**真正的业务判断**：`Task` 聚合根、`PlanMember`、`SchedulePreview`、`WbsOrchestrator`、`FormulaParser`。同样的工作量，这里能抓到会算错工期的缺陷。所以后续切片转领域层。

## 二、`TaskRestoreCopyTest`（21 例，三组）

### 2.1 还原 `Task.restore`（5 例）——历史数据的第一道防线

`restore` 是除 `create` 之外的唯一实例化入口，仓储专用。它的注释写了「不重放校验、不产生事件：库里存的已经是校验过的状态，再校验一遍会在历史脏数据上炸掉」。用例把这句话固化成断言：

| 场景 | 断言要点 |
|---|---|
| 全字段还原 | 24 个字段逐个对齐（含 `constraintDate`、`executorIds`、`version`） |
| **历史行缺字段** | `duration`/`constraintType`/`status`/`executorIds` 为 null → 零工期 / ASAP / NOT_STARTED / 空列表。**上线半年后才被翻出来的老数据全靠这条兜住** |
| 不重放校验 | 造出「汇总任务却有 90 分钟工期」「状态 DONE 但进度 40」的快照，还原后照读、零事件 |
| null 快照 | NPE 且点名 `snapshot`，不静默造空任务 |
| 快照防御性拷贝 | 外部 List 在构造后 append，快照不受影响（`TaskSnapshot` 紧凑构造器里 `List.copyOf`） |

### 2.2 复制 `Task.copy`（3 例）——试算不能污染现场

重算预览走副本。副本若与原对象共享可变状态，一次「预览」就能改脏执行人列表，脏值随下次读取扩散到别的请求。断言：

- 改副本的时间/名称/执行人，原对象三处均不变；
- 副本不带走领域事件（试算事件无订阅者）；
- 复制未持久化任务，`id` 仍为 null、`version` 仍为 0（不凭空造身份）。

### 2.3 属性变更与校验（13 例）

覆盖 `rename`（裁剪/空白/超长）、`assignOwner`/`changeStage`/`changeSystem`/`changeCalendar`（可改可清空——清空是合法业务动作：退回未分配）、`setExecutors`（null→空、入参拷贝、`executorIds()` 只读视图抛 `UnsupportedOperationException`）、`changeStatus`（进度 −1/101 拒、DONE≠100 拒、null 状态用 NPE 而非业务码）、`markMilestone`（已有非零工时时拒 `E30205`）、`lockTime` 幂等、`applySchedule`（里程碑拒非零区间、相同区间不产事件）、软删除后 `ensureEditable` 抛 `E30222`、汇总任务抛 `E30204`、`moveTo` 排序号非法 `E30211` 与 WBS 为 null 的 NPE。

## 三、实测

| 项 | 切片 10 后 | 切片 11 后 |
|---|---|---|
| 全量单测 | 791 例 | **812 例，0 失败** |
| `cutplan-domain` | 75.3%（1866/2479） | **79.2%（1964/2479）** |
| 全项目单测口径 | 76.0%（4955/6524） | **77.5%（5053/6524）** |
| `Task.java` 缺口 | 98 行 | **2 行** |

## 四、剩余 2 行的性质（已判明，不补）

1. **`Task.moveTo` 的 WBS 层级校验（第 131 行）**：`WbsCode.of()` 在解析阶段就拦住了 `level > MAX_DEPTH`（同样抛 `E30202`），所以从公开入口进不到 `moveTo` 的这行判断。属**防御性冗余**——留着不碍事，也拦得住未来绕过 `WbsCode.of` 的构造路径。
2. **`Task.restore` 的 `executorIds == null` 分支（第 506 行）**：`TaskSnapshot` 紧凑构造器已把 null 归一化为 `List.of()`，该三元表达式的 null 侧不可达。同样是防御性冗余。

两处都登记为 **L-66**（观察项，不修）：**防御性冗余分支在单测口径下必然显示为缺口，属 L-62 同类问题**——覆盖率考核需要区分「未测」与「不可达」。

## 五、下一步

1. **切片 12**：`PlanMember`（30 行）+ `SchedulePreview`（27 行）——权限成员校验与预览快照，都是纯领域逻辑，可脱离 DB 测；
2. 之后 `WbsOrchestrator`（23）、`ChangeSet`（21）、`FormulaParser`（19）、`Plan`（19）、`CalendarCalculator`（18）；
3. 领域层推到 85% 后回主线复核二期功能项与「等外部」13 项。

## 六、变更记录

| 版本 | 日期 | 变更 |
|---|---|---|
| V1.0 | 2026-12-18 | 首版：Task 还原/复制/属性变更 21 例，domain 79.2%，Task 缺口 98→2；登记 L-66（防御性冗余分支不可达） |
