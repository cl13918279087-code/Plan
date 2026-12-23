# 投产分时计划系统 · 二期质量切片 45：Web 层入参校验与异常转码（T-S7-02）

- 文档版本：**V1.0**
- 编制/执行：Cework（受陈黎委托）
- 日期：2026-12-23
- 代码基线：切片 44 提交 `fca1361`
- 说明：本片原由自动推进轮执行，**16:46 那轮在工具调用中途中断**（模型未产出最终响应），
  残留了未提交改动与 `GlobalExceptionHandlerBindingEdgeTest` 里 2 个报错用例。
  本次人工接管续做：修掉报错用例、补跑全量、补文档与台账后入库。

---

## 一、本片结论

| 指标 | 切片 44 后 | 切片 45 后 |
|---|---|---|
| adapter-web 行覆盖 | 96.1%（757/788） | **97.3%**（767/788） |
| 全项目 | 97.7%（6411/6560） | **97.9%**（6415/6554） |
| 用例总数 | 1418 | **1433**（单测 1291 + 集成 142） |
| 失败 / 跳过 | 0 / 0 | **0 / 0** |

## 二、产品修复：请求头 userId 未 `trim()`

`BaselineController#currentUserId` 把请求头里的 `userId` 直接 `Long.parseLong(userId)`。
网关或反向代理在头部值后追加空格时（`"1001 "`），解析抛 `NumberFormatException`，
方法按设计回落 `0L`，随后写路径以「操作人不能为空」(`E10001`) 拒绝。

用户侧看到的现象是：**请求头里明明带着人，系统却说没有操作人**。这类问题排查成本极高——
日志里只有「操作人不能为空」，不会有人想到是空格。已改为先 `trim()`。

## 三、新增用例（15 例）

`ParamDegradationContractTest`（11 例）：

- 表单绑定失败（`BindException`）必须给 400 —— 给 5xx 前端会当服务端故障重试，给 400 才会去改入参；
- 同一字段多条错误只留第一条：提示不能因为重复绑定变成一长串；
- **校验异常里一条消息都没有时退回通用文案**：否则前端拿到空 `message` 只能猜；
- 未登记异常类型走兜底 500，但**必须带 traceId**，否则用户报障时开发无法定位；
- 空请求体（`HttpMessageNotReadable`）不得把 Jackson 的英文堆栈抛给前端；
- 上传超限返回 413，不能混成 500。

`GlobalExceptionHandlerBindingEdgeTest`（4 例）：

- `BindException` 字段级提示要带字段名与原因；
- `HandlerMethodValidationException` 空消息列表回落；
- 兜底分支不泄露内部类名。

> 本片踩到一个测试写法坑：`rejectValue` 的绑定目标必须是**有可读属性**的 bean，
> 用 `new Object()` 会直接抛 `NotReadablePropertyException`（不是断言失败，是用例自身报错）。
> 已改为内部 `TaskForm` 静态类，并在注释里写明原因。

## 四、剩余缺口

- application 38 行（`EditLockService` 7 行 + 零散）
- infrastructure 67 行（40 文件零散）
- adapter-web 21 行
- domain 12 行、bootstrap 1 行

## 五、变更记录

| 版本 | 日期 | 变更 |
|---|---|---|
| V1.0 | 2026-12-23 | 首版：Web 层校验与异常转码 15 例 + `trim()` 修复；adapter-web 97.3%，合计 97.9%，用例 1433 例 0 失败 |