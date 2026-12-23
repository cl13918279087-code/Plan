# 投产分时计划系统 · 二期质量切片 57（覆盖率回补 · 基础设施与 bootstrap）V1.0

| 项目 | 内容 |
| --- | --- |
| 切片编号 | 57 |
| 执行时间 | 2026-12-23 22:16–22:40 |
| 执行方式 | Cework 定时任务（「投产分时计划」二期质量连续推进） |
| 代码根 | `08-源代码/cutplan` |
| 起点提交 | `c3d96b9`（切片 56） |
| 范围 | `cutplan-infrastructure` 22 行缺口 + `cutplan-bootstrap` 1 行缺口 |

---

## 一、这一片补什么、为什么是这些

队列 #57 原写「Mapper 接口声明行须 IT 真调用（ExportTemplateMapper 5 / BaselineMapper 5 / TaskMapper 5）」。开工时按
`jacoco.xml` 现状复核，缺口构成已经变了（46b/46c 那两片把网关与模板渲染的一大截补完了）。实际 22 行落在下表这些地方，
共同点是**一旦走错就静默出错**：要么把 null 放进 SQL，要么把非唯一键异常说成「依赖已存在」，要么装配成错的实现类。
本片只补这一类；纯防御性的 `catch` 包装（序列化失败 → `IllegalStateException`）不投入，登记理由见 §三。

| 文件 | 缺口行 | 补测方式 |
| --- | --- | --- |
| `MyBatisPlanCalendarRepository:36` | `findByPlan(null)` 早退 | 探针 Mapper：触库即 `AssertionError` |
| `MyBatisPlanRepository:32` | `bumpVersion(null, …)` 返回 0 | 同上 |
| `MyBatisDependencyRepository:82` | `deleteByTaskIds(planId, null/空)` 返回 0 | 同上 |
| `MyBatisDependencyRepository:65` `:107` | 非 23505 的 `PersistenceException` 原样抛出（含异常链无 SQLState） | 桩 Mapper 抛异常 |
| `MyBatisPlanMemberRepository:20` | 成员不存在 → `Optional.empty()` | 桩 Mapper 返回 null |
| `TaskMapper:140` | `TaskRow#executorIdList` 的 `executorIds==null` → 空表 | 直接构造行载体 |
| `TaskPersistenceConfig:16` `:20` | `@Bean` 交出 `MyBatisTaskRepository` | 直接 new 配置类 + 桩 Mapper |
| `IntegrationProperties:31`（bootstrap） | `getMode()` 默认 `mock` | 默认值 + setter 读回 |

**新增用例 11 例**：`RepositoryGuardBranchTest` 9 例（infrastructure）、`IntegrationPropertiesTest` 2 例（bootstrap）。

## 二、每条断言防的是什么（只列会静默出错的）

1. **`deleteByTaskIds(planId, null) → 0`**：这条最值得钉。实现里 `taskPks == null || isEmpty()` 直接返回 0，
   若哪天被「优化」成直接拼 `IN ()` 或去掉守卫，语义会从「什么都不删」变成「删本计划全部依赖」——
   报错可能都没有，只是重算出来的时间突然全乱了。断言用「Mapper 一旦被调用就抛 `AssertionError`」证明它没触库。
2. **`bumpVersion(null) → 0`**：`planPk` 为 null 若被当成 0 号计划推进，`plan_version` 的并发协商依据就被污染
   （L-80 修复后版本号是拓扑序缓存的唯一失效判据）。
3. **非 23505 异常必须原样抛**：`save()` 的 `catch` 只翻译唯一键违反。若被写成「任何 `PersistenceException` 都翻 E30303」，
   库连不上时用户看到的是「依赖已存在，请勿重复添加」，排查方向被带偏。除 `08003`（连接已关闭）外，
   另加「异常链里根本没有 SQLState」一条——`isUniqueViolation` 遍历 cause 时对 `null` SQLState 的兜底同样是静默错源。
4. **23505 仍要翻译成 E30303**：这是反向守卫——防止上面的加固把正常翻译一起关掉。
5. **`executorIdList()` 返回可改副本**：返回内部列表会让「调用方加执行人」直接改写查询结果行对象，
   同一会话里再读该行就是脏值。
6. **`TaskPersistenceConfig` 交出的是 MyBatis 实现**：装配错（比如误配成内存实现）不会报错，只是重启后数据全丢。
7. **`IntegrationProperties.getMode()` 默认 `mock`**：默认值若变成空串，模式判断落到 else 分支，
   生产上会拿 Mock 把变更单当样例单排进计划，全程无报错（类注释里已写明这是设计要防的事）。

## 三、剩余 13 行：逐条登记（不补，附「何时会变可达」）

| 文件:行 | 内容 | 为什么不补 |
| --- | --- | --- |
| `DefaultTemplateFactory:66-67` | `catch (IOException)` → `UncheckedIOException` | 写的是 `ByteArrayOutputStream`，`write` 不会抛 `IOException`；**若将来改成直接落磁盘文件流，这两行即变可达，须回来补测** |
| `PoiTemplateRenderer:156-157` | `render()` 外层 `catch (IOException)` | 同理：`toBytes()` 写 `ByteArrayOutputStream`；**若新增「直接写目标文件」的导出口，须补测** |
| `PoiTemplateRenderer:228` | `copyStyle` 的 `source == null` 早退 | `Cell#getCellStyle()` 对已创建单元格恒返回非 null（POI 给默认样式）；**若改为按列定义造样式（列定义与模板不同源）即变可达** |
| `PoiTemplateRenderer:371` | `switch (column.type())` 的 `default` 抛 `IllegalStateException` | 枚举全集已覆盖，Java 侧无路可达。**这行就是为「枚举新增类型而这里没跟上」准备的保险**：新增 `ColumnType` 常量时必须回来补测（届时它会先于线上报错） |
| `PoiImportFileReader:90` | 单元格类型 `switch` 的 `default -> null` | `CellType` 全集已列举（NUMERIC/STRING/BOOLEAN/BLANK/_NONE/ERROR/FORMULA）；同上，POI 升级新增类型时才可达 |
| `MappingConfigMapper:91-92` | `writeJson` 的 `catch (Exception)` → `IllegalStateException` | 入参是固定 `record` 列表，Jackson 不会失败；纯包装、无静默语义，不为它构造病态对象 |
| `MyBatisImportJobRepository:83-84` | `writeErrors` 的 `catch (Exception)` | 同上（`ImportRowError` 为固定 record 列表） |
| `MyBatisAuditLogRepository:68-69` | `writeJson(Map<String,Object>)` 的 `catch` | 理论上可放不可序列化对象触发，但那是调用方违约；包装本身不改语义。**若将来允许审计 data 携带任意业务对象，须回来补测** |

## 四、验证结果

```
mvn -o verify -DskipITs=false
七模块 Tests run: 653 + 291 + 214 + 148 + 195 + 15 + 14 = 1530，Failures 0，Errors 0，Skipped 0
BUILD SUCCESS
```

- 用例：1519 → **1530**（单测 1371→1382，集成 148 不变）。
- 覆盖率（jacoco LINE 六模块相加）：**99.06% → 99.21%**（6555/6607）。
  - infrastructure 98.46% → **99.09%**（1414/1427，缺口 22→13）
  - bootstrap 99.04% → **100%**（104/104，缺口 1→0）
  - 其余四模块（domain 99.48 / application 98.78 / web 99.37 / job 100）不变。

## 五、缺陷

**本片未发现产品缺陷**，也未新增遗留问题条目。三条 `switch/ catch` 兜底登记为「设计保险」而非死代码，
理由与「何时变可达」已写进 §三，避免下一轮有人把它们当垃圾删掉。

## 六、下一轮

队列 #57 是本轮最后一条非 BLOCKED 项；补完后基础设施与 bootstrap 的缺口只剩上表登记的不可达行。
下一轮建议：①对全仓剩余缺口做一次「是否还有静默错分支」的复核（domain 13 行、web 5 行、infra 13 行已全部登记）；
②若确认无新可补项，把队列转为「等业务决策/等环境」状态并停止自动推进，避免空转刷提交。
