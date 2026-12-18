# Gate 4 质量门禁存量清零（E-15）V1.0

- 记录时间：2026-12-18 08:10（Asia/Shanghai）
- 代码基线：`50b170c`（本轮修复前）
- 触发事由：首次托管 CI（run `50185909612`，#2）在 `build` 作业 **Gate 4 spotbugs** 红
- 结论：Gate 4 在本机与 CI 口径下**首次真正通过**（`BUILD SUCCESS`），单测 605/0/0/0、checkstyle 0

---

## 1 事实先纠正：Gate 4 从来没有「绿」过

| 说法 | 实际 |
| --- | --- |
| 此前多次记录的「本机 Gate 4 绿 / 6 道门禁全绿」 | **不成立**。CI 从未跑过一次（L-52），本地也未真正执行过 `spotbugs:check` |
| 首次 CI 红是「CI 环境问题」 | 不成立。本机同一条命令 `mvn -B com.github.spotbugs:spotbugs-maven-plugin:4.8.3.1:check` 同样 `exit=1` |

首轮实测存量告警分布（修复前）：

| 模块 | 告警数 | 主要类型 |
| --- | --- | --- |
| `cutplan-domain` | 12 | `EI_EXPOSE_REP`（record 直接持有可变 List/Map/byte[]） |
| `cutplan-application` | 25 | `EI_EXPOSE_REP2`（构造器存注入协作者）、`IA_AMBIGUOUS`（2×High）、`CT_CONSTRUCTOR_THROW` |
| `cutplan-infrastructure` | 47 | MyBatis Row 的 `URF/UWF/UUF`（21）、适配器 `EI_EXPOSE_REP2`、`NP_NULL`、`MS_EXPOSE_REP` |
| `cutplan-adapter-web` | 32 | DTO record 的 `EI_EXPOSE_REP`、可空返回值二次调用、拆箱即装箱 |
| `cutplan-adapter-job` | 1 | 注入协作者 `EI_EXPOSE_REP2` |
| `cutplan-bootstrap` | 3 | `@ConfigurationProperties` 嵌套 getter |

## 2 处理口径：真缺陷改代码，误报进排除清单且逐条写理由

### 2.1 改代码（真缺陷）

| 位置 | 问题 | 处置 |
| --- | --- | --- |
| `FormulaValueCache` / `TopoOrderCache` | 匿名 `LinkedHashMap` 里裸调 `size()`，与 `Map` 继承来的同名方法歧义（**High**） | 去掉匿名子类，改普通 `LinkedHashMap(16,0.75f,true)` + `evictIfNeeded()` 手工淘汰 |
| `LocalObjectStorage.put` | 无子目录时 `target.getParent()` 为 `null` → NPE | 取 `parent` 判空后再 `createDirectories` |
| `RenderRequest` | `byte[]` 模板直接持有、访问器直接返回 | 构造器 `clone()` + 覆写访问器返回 `clone()` |
| `GlobalExceptionHandler.handleMethodNotAllowed` | `getSupportedHttpMethods()` 连写两次，第二次按可空推断 | 先取局部变量 `Set<HttpMethod> supported` 再判空 |
| `PlanEventWebSocketHandler.longParam` | `session.getUri()` 连写两次 | 先取局部 `URI uri` 再判空 |
| `TaskController.create` / `WsConfig$IdentityInterceptor` | `Long` 拆箱后立刻装箱 | 先落局部变量再使用 |
| `TaskSnapshot` / `TaskList` / `TaskNode` / `CreateTaskCommand` / `MappingConfig` / `ImportJob$State` / `ImportFileReader$SheetData` | record 组件直接持有可变集合 | 紧凑构造器 `List.copyOf` / `Set.copyOf`（null 归零） |
| `PoiTemplateRenderer` | 构造器校验抛异常（`CT_CONSTRUCTOR_THROW`） | 标 `final` |

> 踩坑记录（新增 L-54）：`record` 嵌在 `interface` 内是**隐式 public**，只能写显式规范构造器并带 `public` 修饰；紧凑构造器会被 javac 拒（`invalid canonical constructor` / `attempting to assign stronger access privileges`）。

> 踩坑记录（新增 L-55）：把 `UndoService` / `OutboxDispatcher` 标 `final` 消除 `CT_CONSTRUCTOR_THROW` 后，`ApplicationContextLoadTest` 直接失败——**Spring 用 CGLIB 生成子类做事务/审计代理**。二者恢复为非 final，改为排除清单登记。这条同时说明：`CT_CONSTRUCTOR_THROW` 在这类服务上不可用 `final` 解。

### 2.2 写进 `spotbugs-exclude.xml`（误报，逐条带理由，无类名通配）

| 条目 | 理由 |
| --- | --- |
| `ExportRow.values` / `ImportRow.values` / `ImportDiff$DiffItem.before` / `$changes` / `FormulaColumnController$Row.values` | 值可为 `null`（空单元格、算不出的公式），必须用 `unmodifiableMap(LinkedHashMap)` 而非 `Map.copyOf`，SpotBugs 4.8.3 不识别该组合 |
| `application` / `infrastructure` / `adapter.web` / `adapter.job` 包级 `EI_EXPOSE_REP2` | 构造器注入的是容器单例（Mapper / RedisTemplate / JsonHttpClient / ObjectMapper / 领域服务），不是本对象的内部表示；`EI_EXPOSE_REP` 未放开，各层访问器泄漏仍会被抓 |
| `~com\.bank\.cutplan\.infrastructure\..*\$[A-Za-z]+Row` 的 `URF/UWF/UUF` | MyBatis 结果行对象：public 字段由 MyBatis 反射写入、反射读出，编译器与 SpotBugs 都看不到读写点 |
| `InfrastructureJson.mapper` | 配置完成后线程安全、无可变状态，按设计共享单例；`copy()` 要复制一串 serializer 缓存，热路径不划算 |
| `IntegrationProperties.getOrg/getPush/getTicket` | `@ConfigurationProperties` 要求嵌套段可读写，绑定靠 setter |
| `UndoService` / `OutboxDispatcher` 的 `CT_CONSTRUCTOR_THROW` | 必须可继承（见 L-55），构造器只做参数校验 |
| `PlanEventBus$Resume.replay` | `null` 是「断档、需整页重拉」的协议语义，不能替换为空列表；构造时已是新 `ArrayList` 装箱 |

## 3 实证

```
mvn -B test                                                   → BUILD SUCCESS
单测统计（解析 surefire TEST-*.xml）                          → tests=605 failures=0 errors=0 skipped=0
mvn -B com.github.spotbugs:spotbugs-maven-plugin:4.8.3.1:check → BUILD SUCCESS (sb=0)
mvn -B -q checkstyle:check                                    → exit 0
```

修复过程中一次真回归被测试抓住：给 `PlanEventBus$Resume` 加 `List.copyOf` 把 `null` 归一成空列表，`ringBufferEvictsOldestAndReportsGap` 立刻红——说明「补发断档靠 null 表达」不能按常规不可变化处理（已回退并改登记排除）。

## 4 与门禁的关系

- Gate 4 现在**可执行且为绿**，且已绑进 CI `build` 作业第 4 步；此后任何新增告警都会让 `build` 红。
- 排除清单集中在 `08-源代码/cutplan/spotbugs-exclude.xml`，由 `cutplan/pom.xml` 的插件 `excludeFilterFile` 读取；插件声明在 `pluginManagement` 之外、**不带 executions**，默认不绑生命周期，只有 `-Pspotbugs` 时才绑到 `verify`（避免本地 `mvn test`/`mvn verify` 变慢）。
- 纪律：**新增排除条目必须在 XML 里写清「为什么不可变 / 为什么是框架约束」，禁止类名通配**。

## 5 遗留

- L-53：Gate 4 历史「绿」为幽灵结论，已入台账；后续所有「门禁绿」的表述必须附命令与当次输出。
- 尚需：`push` 后观察托管 CI 第二轮，四个作业全绿才可称「托管 CI 绿」（L-52 口径）。

## 6 第二轮 CI 暴露的第二个坑：裸目标 `spotbugs:check` 在干净仓库上必红（L-56）

清完告警后再推，第二轮托管 CI（run `50188664578`）**仍然是红的**，但这次不是告警而是依赖解析：

```
[ERROR] Failed to execute goal on project cutplan-application:
        Could not find artifact com.bank.cutplan:cutplan-domain:jar:1.0.0-SNAPSHOT
```

- 根因：`mvn <plugin>:<goal>` 是**直接调用目标，不走生命周期**，Maven 不会替兄弟模块产出并安装 jar；干净仓库上 application 模块解析不到 domain。
- 为什么本地一直没暴露：本机 `~/.m2` 里躺着历史 `mvn install` 装进去的 domain jar，把问题遮住了。**本机绿 ≠ 干净环境绿**，这条与 L-52 同源。
- 处置：`cutplan/pom.xml` 增 `spotbugs` profile，把 `spotbugs:check` 绑到 `verify`；CI Gate 4 改为
  `mvn -B -Pspotbugs -DskipTests -Djacoco.skip=true verify`（完整反应堆构建，模块间 `target/classes` 依赖天然可见）。
- 实证：用**全新本地仓库**复跑同一条命令（`-Dmaven.repo.local=/tmp/m2g4`，等价于 CI 的干净环境）→ `BUILD SUCCESS`，七个模块的 `spotbugs-check` 全部执行到。
- 口径：凡是「干净环境可能不同」的门禁，验证必须用空仓库或 CI 实跑，不能用本机 `~/.m2` 的残留当证据。

## 7 后续轮次：门禁后面的门禁也是第一次跑

Gate 4 通了以后，后面三个门禁（5/6/7）才第一次真正被执行——它们各自都藏着同类问题：

| 轮次 | run | 结果 | 暴露的问题 | 处置 |
| --- | --- | --- | --- | --- |
| 第 1 轮 | `50185909612` | build 红 | Gate 4 spotbugs 存量 120 条 | 见 §2 |
| 第 2 轮 | `50188664578` | build 红 | 裸目标 `spotbugs:check` 干净仓库拿不到兄弟模块 jar（**L-56**） | `-Pspotbugs` 绑 `verify` |
| 第 3 轮 | `50189585924` | build 红、integration 红 | Gate 5：`-DfailIfNoTests` 是 surefire 2.x 参数，3.2.5 只认 `failIfNoSpecifiedTests`，`-am` 让上游无该测试类的模块直接红；integration：central 429 | 换参数；两条 mvn 加 wagon 重试 |
| 第 4 轮 | `50190255997` | build 红 | Gate 6：`check_errorcode_args.py` 里 `ROOT` 写死 `/Users/clzxr/...`，CI 必 FileNotFoundError | 改 `Path(__file__).resolve().parents[2]` |
| 第 5 轮 | `50190957501` | **全绿 4/4** | — | — |

第 5 轮明细（可复核）：

```
build               ✓ 2m8s   Gate 1 compile / Gate 2 单测 / 覆盖率 / Gate 3 checkstyle
                             / Gate 4 spotbugs / Gate 5 ArchUnit / Gate 6 占位符 / Gate 7 部署脚本自检
integration-tests   ✓ 1m46s  真 PostgreSQL + Redis，*IT 全过
ddl-check           ✓ 29s   空库跑基线 DDL + 关键约束校验
web-test            ✓ 39s   typecheck + vitest 199 + build
```

## 8 口径更新（写进纪律）

1. **「门禁绿」必须附 run id 或命令输出**，不接受只写结论（L-53）。
2. **本机 `~/.m2` 里的残留会遮住干净环境的问题**：涉及依赖解析的门禁，验证要么用空仓库（`-Dmaven.repo.local=…`），要么以 CI 实跑为准（L-56）。
3. **门禁是一条链，前面的红会遮住后面从未被执行过的事实**：本轮 Gate 5/6/7 全部是「第一次真正跑」才暴露的问题。以后新增门禁，第一次上线要单独确认为绿，不能假定「之前没红过 = 会绿」。
4. **CI 脚本里禁止绝对路径**：一律由 `__file__` 推导或使用仓库相对路径（本轮 Gate 6）。
5. `mvn` 并发拉依赖要带 `-Dmaven.wagon.http.retryHandler.count=3`，central 429 不是代码问题但会让作业红。
