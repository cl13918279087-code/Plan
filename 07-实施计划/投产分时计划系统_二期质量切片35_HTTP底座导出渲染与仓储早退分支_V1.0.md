# 投产分时计划系统 · 二期质量切片 35：HTTP 底座 / 导出渲染 / 仓储早退分支（T-S7-02）

- 文档版本：**V1.0**
- 编制/执行：Cework（受陈黎委托）
- 日期：2026-12-23
- 代码基线：切片 34 提交
- 承接：切片 34「下一步」——`PoiTemplateRenderer` / `JsonHttpClient` / 三个仓储

---

## 一、本片结论

| 指标 | 切片 34 后 | 切片 35 后 |
|---|---|---|
| infrastructure 行覆盖 | 91.2%（1282/1406） | **93.5%**（1317/1408） |
| 全项目（单测 + 集成） | 94.3%（6171/6547） | **94.8%**（6206/6549） |
| 集成测试例 | 110 | **122**（+12） |
| 单测（infrastructure 模块） | 16 → | **+33 例**（两组新测试类与补充用例） |
| 失败 / 跳过 | 0 / 0 | **0 / 0** |

新增缺陷 **L-74**（已修复，见 §三）。

## 二、四组测试

### 2.1 `JsonHttpClientTest`（10 例，本机 HttpServer 桩）

底座只有两条硬约定，两条都不能错：

1. **任何网络异常一律翻 `E10006`**。漏一个 `IOException` 出去，用户看到「系统繁忙」，
   值班的人不知道是哪个外部系统挂了。
2. **序列化失败不翻 `E10006`**。那是我们自己的对象有问题；归错类会把代码 Bug
   误报成外部依赖故障，把排查引向错误方向。

覆盖：baseUrl 为空构造即拒（文案带系统名）/ 末尾斜杠归一（否则拼出 `//`，有些网关 404）/
404 视为「明确不存在」返回空 / 非 2xx 带状态码与响应体 / **错误体 >200 字截断**
（整段塞进异常会把日志刷爆）/ 非 2xx 且响应体为空不出现空冒号 / 幂等键走请求头
（无键时**不发空头**）/ POST 空体 / 连不上对端翻 E10006 / 线程中断翻 E10006 **且保留中断标记**。

### 2.2 `PoiTemplateRendererValueTest`（17 例）

主测试盯导出结果对不对，这一组盯**出错时会怎样**：导出是异步任务，异常被吞掉的后果是
用户拿到一份缺列/空列的文件，而且是在会上打开时才发现。

覆盖：数字列认 `" 12.5 "`（模板下载再上传的常见形态）、非数字抛且文案指到列 /
布尔列认 是/true/否/false，其余抛 / 工期按文本写 / 公式列去掉开头的 `=`（不去掉整列 `#NAME?`）/
日期认 `LocalDate`/`LocalDateTime`/`java.util.Date`，其余抛 / 日期时间列认 `LocalDate`（补零点）/
**表头里的公式、布尔、错误值照搬**（公式按公式搬，不能算成常量）/ 合并单元格只写左上角 /
模板只有表头没有锚点行样式不抛 / 临时目录被删后自动补建 / 目录被普通文件占位明确抛 /
空数据行只出表头 / `tmpDir()` 返回绝对规范路径（运维照此清理）。

### 2.3 三个仓储的**早退分支**（12 例）

这一组不是为覆盖率而写：早退挡的是**调用方传 null / 空集合**的路径，而调用方大多是排程器
与批量作业——参数为空时若往下走 SQL，得到的是 `in ()` 语法错误或**全表更新**。

- `MyBatisTaskRepositoryIT` +5：null 主键/null 编号/空集合/`limit<=0` 窗口/空批量更新/
  空前缀子树/新旧前缀相同；`findWbsCode` 查不到返回空 Optional。
- `ChangeSetRepositoryIT` +3：撤销不存在的变更集 → **E10001「不存在」而不是 E30401「已撤销」**
  （令牌可重放，提示若反了，用户会以为自己的操作被撤销过）；栈深度上限 <=0 不查库；空查询返回 Optional.empty。
- `ImportJobRepositoryIT` +3：`errors` 列为 NULL（建任务的初始形态）、空数组、
  **存了非数组 JSON 时明确抛反序列化失败**（静默当空会让错误行凭空消失）。

## 三、L-74：模板不是真的 xlsx 时漏出 POI 英文异常

用户把 `.xls` 直接改扩展名上传，`new XSSFWorkbook(...)` 抛的是
`NotOfficeXmlFileException`——它是 **RuntimeException**，不会被 `catch (IOException)` 接住，
最终以 `No valid entries or contents found, this is not a valid OOXML ...` 冒到导出任务里。
用户看到的是一句英文堆栈，不知道该做什么。

**修法**：新增 `openTemplate(...)`，把这一类翻成
「模板不是有效的 .xlsx 文件（常见原因：把 .xls 改了扩展名，请另存为 .xlsx 后重试）」。
只翻这一种异常，其它 `IOException` 仍然走原来的「导出文件生成失败」。

## 四、不可达 / 防御性分支登记（本片新增）

1. `MyBatisImportJobRepository:64,75,76`——`created_at`/`created_by` 在 DDL 里是 `NOT NULL`，
   「创建时间为空」在真库上造不出来（测试已按此调整，并保留空 `errors` 的真实形态）。
2. `MyBatisTaskRepository:264,276`——`Duration` 构造即 `Duration.zero()`、`executorIds`
   在 `TaskSnapshot` 紧凑构造器里已归一成 `List.of()`，恒非 null。
3. `JsonHttpClient:128`——`HttpResponse.body()` 对 `ofString()` 恒非 null（JDK 契约）。
4. `PoiTemplateRenderer:228`——`baseStyle(...)` 返回 null 时 `continue`：需要「列定义指向
   模板里不存在的列」，而列定义由导出模板配置生成，两者同源。

## 五、infrastructure 剩余缺口（91 行 / 40 文件）

| 文件 | 缺口 | 计划 |
|---|---|---|
| `MappingConfigMapper` | 11 | 切片 36（映射配置仓储 IT，含 XML 各语句） |
| `TaskIdMapper` | 10 | 切片 36（编号生成器：全局/按计划两种模式） |
| `PoiTemplateRenderer` | 8 | 剩余为 IO 失败分支（磁盘只读等），登记 |
| `MyBatisChangeSetRepository` | 7 | `toDomain` 空值兜底 + `PersistenceException` 非唯一冲突分支 |
| `BaselineMapper` | 7 | 切片 36 |
| `PoiImportFileReader` | 6 | 切片 36（导入读取失败分支） |
| 其余 34 文件 | 42 | 随对应仓储 IT 走 |

## 六、变更记录

| 版本 | 日期 | 变更 |
|---|---|---|
| V1.0 | 2026-12-23 | 首版：JsonHttpClient 10 例 + PoiTemplateRendererValue 17 例 + 三仓储 12 例；修复 L-74；infrastructure 93.5%，合计 94.8% |