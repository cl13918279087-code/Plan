# 二期质量切片 56 · 覆盖率回补（Web 层）V1.0

- 日期：2026-12-23
- 范围：`cutplan-adapter-web` 残余 21 行（JaCoCo `mi>0` 口径）中的**可静默出错分支**
- 结论：web 97.34% → **99.37%**（783/788）；整体 **99.06%**（6545/6607）；用例 **1519**（单测 1371 + 集成 148），0 失败 0 跳过
- 新增用例：8（`WebResidualBranchTest` 6 + `WsIdentityInterceptorResidualTest` 2）

## 一、为什么补这些

本片只挑「错了也不报错，只是悄悄换了个人/换了个数」的分支。纯报错分支（返回码、错误文案）此前切片 45 已覆盖，不重复投入。

### 1. 操作人请求头解析失败（4 个控制器）

`TaskController` / `DependencyController` / `ImportController` / `ExportController` / `BaselineController` 各自有一份 `parseUser`：
请求头 `X-User-Id` 非数字时，前四个退回 `0`、任务接口退回 `null`。若哪天误写成 `Long.valueOf` 不接住异常，
症状是**整个接口 500**；若误退回 `1`，症状是**审计记到别人头上**且没有任何提示。用例逐一钉住：
非数字 → 任务接口落库操作人为 `null`、事件载荷操作人空串；其余四个接口落 `0`（系统用户）。

### 2. 上传文件读不出来

`ImportController#read` 把 `IOException` 转成 `UncheckedIOException` 并**带上原文件名**。
若吞成通用失败，值班只看到「导入失败」，不知道是哪个文件、也分不清是磁盘问题还是模板问题。用例断言异常类型与消息含文件名。

### 3. 身份头缺省时的事件载荷

任务新建/更新/删除/移动、基线发布都会把 `operatorId` 写进 WebSocket 事件。没带头时必须是空串，
写成 `null` 会让前端显示 "null" 或整条事件被判脏丢弃。用例断言四个任务事件 + 一个基线事件的操作人字段。

### 4. WebSocket 握手 planId 归一

`WsConfig.IdentityInterceptor` 把 `planId=abc` 解析为 `null` → 属性落 `0` 并**拒绝握手**。
若误写成放行，客户端会订阅到 `planId=0` 的公共频道，看到别人的计划事件（越权读取）。用例断言拒绝 + 属性为 0，以及
路径形态 `/ws/plan/1024` 正常放行。

### 5. 公式列保存的请求体归一

`{columns: null}` 视为「清空全部列」而不是抛 NPE；`Row.values` 为 null 归一空表。用例断言保存收到空列表、操作人为 0。

### 6. 事件与总线的 null 归一

`PlanEvent` 载荷 null → 不可变空表（否则 `Map.copyOf` 在序列化时 NPE，整条推送丢）；
`PlanEventBus#subscriberCount` 对从未产生事件的计划返回 0（运维查在线数不能吃 NPE）。

## 二、发现的问题

**L-83（新登记，未修，低危）**：`TaskController#move` 把**原始请求头字符串**写进事件载荷（`operatorId` 直接取 `userId`），
而其余三个写接口按值写。表现：`X-User-Id: abc` 时库内审计操作人为 `null`，事件里却是 `abc`；
前端按事件拼「XX 移动了任务」会显示成 `abc`。同一计划的两个观察者因此看到不同操作人。
**为何不本轮改**：改哪一边（事件也留空，还是解析失败就拒请求）属接口契约口径，需陈黎确认；且不影响数据正确性。
用例已把当前行为钉住（`events.get(3).operatorId == "abc"`），改动时会红。

## 三、未覆盖的 5 行（登记理由）

| 位置 | 行 | 理由 | 何时变可达 |
|---|---|---|---|
| `PlanAccessInterceptor` | 176/194/200 | `request.getRequestURI()` 为 null；导出/导入 job 的 `toLong` 返回 null | Spring 的 `MockHttpServletRequest` 永远给非空 URI；正则 `(\d+)` 只捕数字，`toLong` 不可能失败 |
| `GlobalExceptionHandler` | 58/59 | `@Value` setter，容器注入时调用，单测不建 Spring 上下文 | 若改为构造注入或加配置绑定测试 |
| `GlobalExceptionHandler` | 238 | 校验错误 Map 有 ≥2 项时的 `reduce` 合并 | 需要同一请求触发两个不同字段的约束错误；现有 DTO 校验在首个字段就短路，需先关闭 fail-fast |
| `FormulaColumnController` | 62 | `request.columns() == null`：`SaveRequest` 紧凑构造器已把 null 归一为 `List.of()`，该三元分支恒走 else | 若删除紧凑构造器的归一（届时须回来补测） |
| `FormulaColumnController` | 137 | `Row.values == null`：`Row.of` 构造时必给 `LinkedHashMap` | 若新增第二个工厂从外部 Map 构造 |
| `PlanQueryController` | 76/114/116 | `PlanPage.items` null 与 `cutoverWindow` 为 null：`Plan` 聚合根构造即保证窗口非空（`PlanTest` 已钉），分页 items 由仓储 `List.copyOf` 给 | `Plan` 允许无窗口创建（改领域模型）时 |
| `PlanEventWebSocketHandler` | 123 | 握手 query 里没有 `planId=` 键时返回 0 | 若去掉 `?planId=` 兜底解析 |
| `PlanEventBus` | 151 | 缓冲区非空被淘汰到空且 `lastSeq>0`，仅 `BUFFER_SIZE` 调小时出现 | 缓冲区可配置时 |

## 四、验证

```
mvn -o verify -DskipITs=false
653 + 291 + 205 + 148 + 195 + 15 + 12 = 1519 例，Failures 0, Errors 0, Skipped 0
```

- `cutplan-adapter-web`：**99.37%**（783/788），较上轮 97.34%（767/788）增 16 行（JaCoCo 行口径；`mi>0` 的残余从 36 处降到 14 处，含半覆盖行）
- 全项目：**99.06%**（6545/6607），上轮 98.82%（6529/6607）